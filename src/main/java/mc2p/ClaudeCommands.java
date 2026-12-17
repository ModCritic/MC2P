package mc2p;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import mc2p.mixin.EntitySelectorAccessor;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.coordinates.LocalCoordinates;
import net.minecraft.commands.arguments.coordinates.WorldCoordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Commands Claude runs in creative, and the command blocks it places. Every command
 * is checked here first, on your client, with vanilla's own command parser:
 * <ul>
 * <li>only building and world commands (an allowlist; a blocklist leaks every command it forgets to name),</li>
 * <li>targets are the mannequin, entity selectors that name a non-player type, or the local player (never
 * another player), and never kill, clear or harm a player,</li>
 * <li>no commands hidden in data (command blocks, command minecarts, sign click commands), since
 * those run with an OP's permission for whoever triggers them,</li>
 * <li>no character the server kicks a player for.</li>
 * </ul>
 * Each command runs as the mannequin ({@code execute as/at/rotated as}), one at a time, with a
 * marker command after it so every reply in between is known to belong to it.
 */
public final class ClaudeCommands {
	static final Set<String> ALLOWED = Set.of("setblock", "fill", "clone", "place", "summon", "kill", "tp", "teleport", "data", "item",
		"effect", "time", "weather", "particle", "playsound", "fillbiome", "execute");
	/** Never run on a player, the local player included: they take away health or items. */
	static final Set<String> NOT_ON_PLAYERS = Set.of("kill", "clear", "item", "damage");
	/** The marker sent after each command; its reply ("The time is ...") ends that command's replies. */
	private static final String MARKER = "time query gametime", MARKER_KEY = "commands.time.query.gametime"; // TimeCommand.java:159

	private ClaudeCommands() {}

	/** What a checked command does, as far as the mod needs to know. */
	/** self: the command uses @s for the mannequin, so it has to run "as" it (and its errors don't come back). */
	record Checked(List<String> commands, @Nullable BlockPos fillFrom, @Nullable BlockPos fillTo, @Nullable BlockState fillState,
		Set<net.minecraft.world.level.block.state.properties.Property<?>> fillProps, boolean self) {}

	/** Null when the command passes every check; otherwise why not, in words. Client thread. */
	static @Nullable String refuse(String command) {
		Object r = check(command);
		return r instanceof String why ? why : null;
	}

	/** A {@link Checked}, or the reason it's refused. Client thread. */
	static Object check(String raw) {
		String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
		for (int i = 0; i < cmd.length(); i++) {
			if (!StringUtil.isAllowedChatCharacter(cmd.charAt(i))) {
				return "refused: it contains a character the server would kick your user for (a section sign, newline or control character)";
			}
		}
		String lower = cmd.toLowerCase(Locale.ROOT);
		if (lower.contains("command_block") || lower.contains("command:")) {
			return "refused: commands inside command blocks or command minecarts go through mc2p_command_block, which checks them";
		}
		if (lower.contains("click_event") || lower.contains("clickevent") || lower.contains("run_command")) {
			return "refused: a click command (on a sign, a book or chat text) runs with an OP's permission for whoever clicks it";
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() == null || mc.player == null) {
			return "not in a world";
		}
		ParseResults<SuggestionContext> parse = parseCommand(mc, cmd);
		if (!parse.getExceptions().isEmpty()) {
			CommandSyntaxException e = parse.getExceptions().values().iterator().next();
			return "the server wouldn't accept it: " + e.getMessage();
		}
		if (parse.getReader().canRead() || parse.getContext().getCommand() == null && lastChild(parse.getContext()).getCommand() == null) {
			return "the server wouldn't accept it: the command is incomplete or has extra text at " + parse.getReader().getCursor();
		}
		List<String> used = new ArrayList<>();
		boolean asPlayer = false; // after "execute as <a player>", @s is that player
		boolean seenAs = false, self = false;
		BlockPos from = null, to = null;
		BlockState state = null;
		Set<net.minecraft.world.level.block.state.properties.Property<?>> props = Set.of();
		Mannequin m = Avatar.entity();
		for (CommandContextBuilder<SuggestionContext> b = parse.getContext(); b != null; b = b.getChild()) {
			List<ParsedCommandNode<SuggestionContext>> nodes = b.getNodes();
			if (nodes.isEmpty()) {
				continue;
			}
			String first = nodes.get(0).getNode() instanceof LiteralCommandNode<?> lit ? lit.getLiteral() : "";
			boolean isCommand = commandTree(mc).getRoot().getChild(first) != null && !first.equals("as") && !first.equals("at");
			String current = isCommand ? first : "execute";
			if (isCommand) {
				used.add(first);
				if (!ALLOWED.contains(first)) {
					return "refused: /" + first + " isn't one of the building and world commands you may run (" + String.join(", ", sorted(ALLOWED)) + ")";
				}
			}
			// "execute as <targets>" sits in the same step as "execute" itself, so look at every literal in it
			boolean asSub = nodes.stream().anyMatch(n -> n.getNode() instanceof LiteralCommandNode<?> l && l.getLiteral().equals("as"));
			for (Map.Entry<String, ParsedArgument<SuggestionContext, ?>> a : b.getArguments().entrySet()) {
				Object v = a.getValue().getResult();
				if (v instanceof EntitySelector sel) {
					if (sel.isSelfSelector() && !seenAs) {
						self = true;
					}
					String why = selector(sel, current, asPlayer, mc);
					if (why != null) {
						return why;
					}
					if (asSub) {
						asPlayer = reachesPlayer(sel, mc);
						seenAs = true;
					}
				}
				if (v instanceof Holder<?> h && h.value() instanceof MobEffect effect && effect.getCategory() == MobEffectCategory.HARMFUL
						&& targetsPlayer(b, asPlayer, mc)) {
					return "refused: a harmful effect on a player is off, like kill and clear";
				}
			}
			if (b == parse.getContext() && m != null && (first.equals("fill") || first.equals("setblock"))) {
				// Only a top-level fill or setblock is remembered: an execute in front can move where it lands.
				Vec3 origin = Motor.serverPos(m);
				Vec2 rot = new Vec2(Motor.pitch(), Motor.yaw());
				Object posArg = arg(b, first.equals("fill") ? "from" : "pos");
				Object toArg = first.equals("fill") ? arg(b, "to") : posArg;
				Object blockArg = arg(b, "block");
				if (posArg instanceof Coordinates c1 && toArg instanceof Coordinates c2 && blockArg instanceof BlockInput bi) {
					from = resolve(c1, origin, rot);
					to = resolve(c2, origin, rot);
					state = bi.getState();
					props = bi.getDefinedProperties();
				}
			}
		}
		return new Checked(used, from, to, state, props, self);
	}

	private static CommandContextBuilder<SuggestionContext> lastChild(CommandContextBuilder<SuggestionContext> b) {
		while (b.getChild() != null) {
			b = b.getChild();
		}
		return b;
	}

	private static @Nullable Object arg(CommandContextBuilder<SuggestionContext> b, String name) {
		ParsedArgument<SuggestionContext, ?> a = b.getArguments().get(name);
		return a == null ? null : a.getResult();
	}

	/**
	 * The client's command tree. 26.4 keeps it in a SuggestionBox (ClientCommonPacketListenerImpl.commandSuggestions()),
	 * whose dispatcher is CommandBox's protected field.
	 */
	@SuppressWarnings("unchecked")
	private static com.mojang.brigadier.CommandDispatcher<SuggestionContext> commandTree(Minecraft mc) {
		try {
			var f = net.minecraft.commands.CommandBox.class.getDeclaredField("dispatcher");
			f.setAccessible(true);
			return (com.mojang.brigadier.CommandDispatcher<SuggestionContext>) f.get(mc.getConnection().commandSuggestions());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("can't read the client's command tree", e);
		}
	}

	/**
	 * Parses as the client does in 26.4: CommandBox.parseWithContext, which binds the parse context some argument types
	 * read (CommandBox.grabParseContext); a bare dispatcher.parse leaves it unbound.
	 */
	@SuppressWarnings("unchecked")
	private static ParseResults<SuggestionContext> parseCommand(Minecraft mc, String cmd) {
		try {
			var m = net.minecraft.commands.CommandBox.class.getDeclaredMethod("parseWithContext", String.class, net.minecraft.commands.ParseContext.class);
			m.setAccessible(true);
			return (ParseResults<SuggestionContext>) m.invoke(mc.getConnection().commandSuggestions(), cmd, mc.getConnection().getSuggestionsProvider());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("can't parse with the client's command tree", e);
		}
	}

	/** Where coordinates land when the command runs as the mannequin, as the server will resolve them. */
	static BlockPos resolve(Coordinates c, Vec3 origin, Vec2 rot) {
		if (c instanceof LocalCoordinates lc) {
			// 26.4: apply lives on LocalCoordinates' records.
			return BlockPos.containing(lc instanceof LocalCoordinates.XYZ xyz ? xyz.apply(origin, rot) : ((LocalCoordinates.XZ) lc).apply(origin, rot));
		}
		if (c instanceof WorldCoordinates wc) {
			return BlockPos.containing(wc.x().get(origin.x), wc.y().get(origin.y), wc.z().get(origin.z));
		}
		return BlockPos.containing(origin);
	}

	private static List<String> sorted(Set<String> s) {
		List<String> l = new ArrayList<>(s);
		l.sort(null);
		return l;
	}

	/** Null when this selector is fine for this command. */
	private static @Nullable String selector(EntitySelector sel, String command, boolean asPlayer, Minecraft mc) {
		boolean player = asPlayer && sel.isSelfSelector() || reachesPlayer(sel, mc);
		if (!sel.isSelfSelector()) {
			EntitySelectorAccessor acc = (EntitySelectorAccessor) sel;
			String name = acc.mc2p$playerName();
			UUID id = acc.mc2p$entityUUID();
			Mannequin m = Avatar.entity();
			if (name != null) {
				if (!name.equalsIgnoreCase(mc.player.getGameProfile().name())) {
					return "refused: commands may target your user by name, but no other player (" + name + ")";
				}
			} else if (id != null) {
				if (!id.equals(mc.player.getUUID()) && (m == null || !id.equals(m.getUUID()))) {
					return "refused: a UUID may only be your user's or the mannequin's";
				}
			} else if (!sel.includesEntities()) {
				return "refused: @a, @p and @r can reach other players; name your user instead";
			} else if (!(acc.mc2p$type() instanceof EntityType<?> et) || et == net.minecraft.world.entity.EntityTypes.PLAYER) {
				return "refused: give @e or @n one entity type that isn't a player, like @e[type=cow] (tags and type=! can reach players)";
			}
		}
		if (player && NOT_ON_PLAYERS.contains(command)) {
			return "refused: /" + command + " never runs on a player, your user included (only the mannequin itself, as @s)";
		}
		return null;
	}

	/** Whether a selector can pick a player: the local player by name or UUID, or @s after "execute as" a player. */
	private static boolean reachesPlayer(EntitySelector sel, Minecraft mc) {
		if (sel.isSelfSelector()) {
			return false; // the mannequin, unless an "execute as" changed it (tracked by the caller)
		}
		EntitySelectorAccessor acc = (EntitySelectorAccessor) sel;
		return acc.mc2p$playerName() != null || mc.player != null && mc.player.getUUID().equals(acc.mc2p$entityUUID()) || !sel.includesEntities()
			|| acc.mc2p$type() == net.minecraft.world.entity.EntityTypes.PLAYER;
	}

	private static boolean targetsPlayer(CommandContextBuilder<SuggestionContext> b, boolean asPlayer, Minecraft mc) {
		for (ParsedArgument<SuggestionContext, ?> a : b.getArguments().values()) {
			if (a.getResult() instanceof EntitySelector sel && (reachesPlayer(sel, mc) || asPlayer && sel.isSelfSelector())) {
				return true;
			}
		}
		return false;
	}

	// ---- running ----

	/** Runs the list in order on the bridge thread: check, send, wait for the marker, stop at the first failure. */
	static String run(List<String> commands) throws Exception {
		Minecraft mc = Minecraft.getInstance();
		StringBuilder out = new StringBuilder();
		int n = 0;
		for (String raw : commands) {
			n++;
			String cmd = raw.strip().startsWith("/") ? raw.strip().substring(1) : raw.strip();
			Object c = mc.submit(() -> {
				if (!Actions.creative()) {
					return "only in creative: hand your user the command instead";
				}
				return Avatar.entity() == null ? Body.outOfRange() : check(cmd);
			}).get(5, TimeUnit.SECONDS);
			if (c instanceof String why) {
				return out.append(n).append(". /").append(cmd).append(" -> ").append(why).append("\nstopped there").toString();
			}
			Checked ok = (Checked) c;
			var replies = Feedback.collectUntil(MARKER_KEY, 5000);
			mc.submit(() -> {
				// "execute as/at" forks, and a fork never reports errors (ExecuteCommand.java:156). "positioned" and
				// "rotated <angles>" don't, so commands without @s run from the mannequin's exact spot and facing.
				Mannequin mq = Avatar.entity();
				if (ok.self() || mq == null) {
					UUID m = Avatar.uuid();
					Avatar.send("execute as " + m + " at " + m + " rotated as " + m + " run " + cmd);
				} else {
					Vec3 at = Motor.serverPos(mq);
					Avatar.send(String.format(Locale.ROOT, "execute positioned %.5f %.5f %.5f rotated %.3f %.3f run %s", at.x, at.y, at.z,
						Motor.yaw(), Motor.pitch(), cmd));
				}
				Avatar.send(MARKER);
			}).get(5, TimeUnit.SECONDS);
			List<Component> got;
			try {
				got = replies.get(6, TimeUnit.SECONDS);
			} catch (Exception e) {
				return out.append(n).append(". /").append(cmd).append(" -> no replies (is the gamerule send_command_feedback off?)").toString();
			}
			// Only this command's replies, and errors, which carry no command's key: the mod's other commands can answer
			// inside the same window. Motor's creative re-assert of Invulnerable answers "Nothing changed" when the tag is
			// already set, and once made a wall fill read as failed (2026-12-16). If none match, a command whose replies
			// don't carry its root's key keeps them all.
			String mine = Avatar.replyPrefix(cmd);
			List<Component> own = got.stream().filter(r -> ownReply(r, mine)).toList();
			if (!own.isEmpty()) {
				got = own;
			}
			boolean failed = got.stream().anyMatch(ClaudeCommands::isFailure);
			out.append(n).append(". /").append(cmd).append(" -> ").append(failed ? "failed: " : "");
			out.append(got.isEmpty() ? (ok.self() ? "no reply: it failed or found nothing to act on (commands using @s can't report errors)"
				: "done, no reply") : String.join(" | ", got.stream().map(Component::getString).toList()));
			if (!failed && ok.fillFrom() != null && ok.fillState() != null) {
				Thread.sleep(500); // let the change reach your client, and water flow if it's going to
				out.append(mc.submit(() -> confirmFill(ok.fillFrom(), ok.fillTo(), ok.fillState(), ok.fillProps())).get(5, TimeUnit.SECONDS));
			}
			out.append('\n');
			if (failed) {
				return out.append("stopped there").toString();
			}
		}
		return out.toString().strip();
	}

	/** A reply to the command with this reply-key prefix, or an error (no "commands." key of another command). */
	private static boolean ownReply(Component reply, String prefix) {
		// The reply's first translation key: a failure comes as an empty red component around the message
		// (CommandSourceStack.sendFailure), so the key is usually one level down.
		String key = null;
		java.util.ArrayDeque<Component> todo = new java.util.ArrayDeque<>();
		todo.add(reply);
		for (int n = 0; key == null && !todo.isEmpty() && n < 16; n++) {
			Component c = todo.poll();
			if (c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t) {
				key = t.getKey();
			} else {
				todo.addAll(c.getSiblings());
			}
		}
		return key == null || !key.startsWith("commands.") || key.startsWith(prefix);
	}

	private static boolean isFailure(Component c) {
		var color = c.getStyle().getColor();
		if (color != null && color.equals(net.minecraft.network.chat.TextColor.fromLegacyFormat(ChatFormatting.RED))) {
			return true;
		}
		for (Component s : c.getSiblings()) {
			if (isFailure(s)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * A fill or setblock is absolute, so it's confirmed once the blocks your client now has in that box
	 * match what was asked; for an air fill, that no water or lava has flowed in. Only the confirmed
	 * cells go into the memory.
	 */
	private static String confirmFill(BlockPos a, BlockPos b, BlockState want, Set<net.minecraft.world.level.block.state.properties.Property<?>> named) {
		ClientLevel level = Minecraft.getInstance().level;
		BlockPos lo = BlockPos.min(a, b), hi = BlockPos.max(a, b);
		long size = (long) (hi.getX() - lo.getX() + 1) * (hi.getY() - lo.getY() + 1) * (hi.getZ() - lo.getZ() + 1);
		if (size > 32768) {
			Memory.filled(lo, hi, want);
			return " (too big to check block by block; remembered as one box)";
		}
		int match = 0, fluid = 0, other = 0;
		for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
			BlockState now = level.getBlockState(p);
			// The block, and only the properties the command named: walls, bars, panes and fences change their connection
			// properties as soon as they have neighbors, so a full-state match would never confirm them (seen 2026-12-09).
			if (now.is(want.getBlock()) && named.stream().allMatch(pr -> now.getValue(pr).equals(want.getValue(pr))) || want.isAir() && now.isAir()) {
				match++;
				if (!want.isAir()) {
					Memory.placed(p, now);
				} else {
					Memory.removed(p);
				}
			} else if (want.isAir() && !now.getFluidState().isEmpty()) {
				fluid++;
			} else {
				other++;
			}
		}
		return String.format(Locale.ROOT, " (confirmed %d of %d blocks%s%s)", match, size,
			fluid > 0 ? "; water or lava flowed into " + fluid : "", other > 0 ? "; " + other + " hold something else" : "");
	}

	// ---- command blocks ----

	/** Repeating and always-active blocks Claude placed, so despawning can switch them off. */
	static final List<BlockPos> ARMED = new ArrayList<>();

	/** Places a filled command block where the crosshair would place a block. Client thread. */
	static String placeCommandBlock(String command, String kind, boolean conditional, boolean alwaysActive) {
		Mannequin m = Avatar.entity();
		ClientLevel level = Minecraft.getInstance().level;
		if (m == null) {
			return Body.outOfRange();
		}
		if (!Actions.creative()) {
			return "only in creative";
		}
		String cmd = command.strip().startsWith("/") ? command.strip().substring(1) : command.strip();
		Object c = check(cmd);
		if (c instanceof String why) {
			return "the command inside: " + why;
		}
		Block block = switch (kind.toLowerCase(Locale.ROOT)) {
			case "chain" -> Blocks.CHAIN_COMMAND_BLOCK;
			case "repeating", "repeat" -> Blocks.REPEATING_COMMAND_BLOCK;
			default -> Blocks.COMMAND_BLOCK;
		};
		String note = "";
		if (block != Blocks.COMMAND_BLOCK && alwaysActive && ((Checked) c).commands().contains("summon")) {
			// A block that summons every tick has to stop when someone breaks its redstone,
			// or the entities pile up until the world can't load.
			alwaysActive = false;
			note = "; set to Needs Redstone, since a " + kind + " block that summons must be stoppable by breaking its power";
		}
		ItemStack stack = new ItemStack(block.asItem());
		BlockPlaceContext ctx = Hands.placeContext(m, level, stack);
		if (ctx == null) {
			return "nowhere to place it under the crosshair within 4.5 blocks: look at the face of a block in reach first"
				+ " ([aimAt] f r u, or [pitch] down at the floor)";
		}
		BlockState st = block.getStateForPlacement(ctx);
		if (st == null) {
			return "can't place a command block there";
		}
		st = st.setValue(BlockStateProperties.CONDITIONAL, conditional);
		BlockPos p = ctx.getClickedPos();
		Avatar.send("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(st)
			+ "{Command:" + StringTag.quoteAndEscape(cmd) + ",auto:" + (alwaysActive ? "1b" : "0b") + ",TrackOutput:1b}");
		Avatar.send("execute at " + m.getUUID() + " run playsound minecraft:block.stone.place block @a " + p.getX() + " " + p.getY() + " " + p.getZ());
		Hands.markAction(p);
		Memory.placed(p, st);
		if (block == Blocks.REPEATING_COMMAND_BLOCK || alwaysActive) {
			ARMED.add(p.immutable());
		}
		return "placed a " + (block == Blocks.COMMAND_BLOCK ? "" : kind.toLowerCase(Locale.ROOT) + " ") + "command block facing "
			+ st.getValue(BlockStateProperties.FACING).getName() + (alwaysActive ? ", always active" : ", needs redstone") + (conditional ? ", conditional" : "") + note;
	}

	/** On despawn: switch off every repeating or always-active block Claude placed that's still a command block. */
	static void disarm() {
		ClientLevel level = Minecraft.getInstance().level;
		for (BlockPos p : ARMED) {
			if (level != null && level.getBlockState(p).hasProperty(BlockStateProperties.CONDITIONAL)) {
				Avatar.send("data merge block " + p.getX() + " " + p.getY() + " " + p.getZ() + " {auto:0b}");
			}
		}
		ARMED.clear();
	}

	static String armedList() {
		return ARMED.isEmpty() ? "" : ARMED.stream().map(p -> p.getX() + " " + p.getY() + " " + p.getZ()).reduce((x, y) -> x + "; " + y).orElse("");
	}
}
