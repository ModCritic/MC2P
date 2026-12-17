package mc2p;

import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.vault.VaultState;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Vaults, by a player's rules. VaultBlock.useItemOn takes any item on an active vault, which is when
 * item_used_on_block fires (Under Lock and Key, Revaulting), and VaultBlockEntity.Server.tryInsertKey decides: the
 * vault's own key (config.key_item, a trial key by default), and a player it hasn't rewarded yet (its
 * server_data.rewarded_players, by UUID). Then it rolls its loot table (config.loot_table) for that player, takes the
 * key and remembers them. The server only does this for a Player, so the mod asks the vault's data and does the same
 * with commands: /loot from the vault's table (the reward tables read neither the key nor the player, so the odds are
 * the same) into its items_to_eject, the mannequin's UUID added to the list, and the vault set to unlocking: from there
 * its own states eject the reward one item at a time, as for a player.
 * A vault is only active with a player near it (VaultConfig's player detector), so the local player has to be there.
 */
final class Vault {
	private static final String DEFAULT_TABLE = "minecraft:chests/trial_chambers/reward";

	private Vault() {}

	private static String xyz(BlockPos p) {
		return p.getX() + " " + p.getY() + " " + p.getZ();
	}

	private static void sound(String id, BlockPos p) {
		Avatar.send(String.format(Locale.ROOT, "playsound minecraft:%s block @a %.1f %.1f %.1f", id, p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5));
	}

	/** BlockUses.blockSide: right click on a vault with something in hand. Null when it isn't a vault. */
	static @Nullable String use(Mannequin m, ClientLevel level, ItemStack held, BlockHitResult hit, boolean creative) {
		BlockPos p = hit.getBlockPos();
		BlockState s = level.getBlockState(p);
		if (!s.is(Blocks.VAULT)) {
			return null;
		}
		if (s.getValue(VaultBlock.STATE) != VaultState.ACTIVE) {
			return "the vault is shut: it only opens with a player standing near it, and not while it's giving out a reward";
		}
		Advancements.itemUsedOnBlock(p, s, held);
		ItemStack key = held.copyWithCount(1);
		int slot = Inventory.selected();
		Feedback.expectAlways(Set.of("commands.data.block.query", "arguments.nbtpath.nothing_found"), 4000).whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
			if (r == null || !(BlockUses.first(r).getContents() instanceof TranslatableContents tc) || !tc.getKey().equals("commands.data.block.query")) {
				Events.add("the vault didn't answer", null);
				return;
			}
			try {
				CompoundTag root = TagParser.parseCompoundFully(((Component) tc.getArgs()[tc.getArgs().length - 1]).getString());
				insert(m, level, p, root, key, slot, creative);
			} catch (Exception e) {
				Mc2pClient.LOG.warn("mc2p: couldn't read a vault", e);
			}
		}));
		Avatar.send("data get block " + xyz(p));
		return "held the " + Inventory.name(key) + " to the vault";
	}

	private static void insert(Mannequin m, ClientLevel level, BlockPos p, CompoundTag root, ItemStack key, int slot, boolean creative) {
		CompoundTag config = root.getCompoundOrEmpty("config");
		var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		ItemStack wanted = config.get("key_item") instanceof Tag t ? ItemStack.CODEC.parse(ops, t).result().orElse(new ItemStack(Items.TRIAL_KEY)) : new ItemStack(Items.TRIAL_KEY);
		String table = config.getStringOr("loot_table", DEFAULT_TABLE);
		// VaultBlockEntity.Server.isValidToInsert: the same item with the same components, enough of them.
		if (!ItemStack.isSameItemSameComponents(key, wanted) || Inventory.get(slot).getCount() < wanted.getCount() && !creative) {
			sound("block.vault.insert_item_fail", p);
			Events.add("the vault won't take the " + Inventory.name(key) + " (it wants a " + Inventory.name(wanted) + ")", null);
			return;
		}
		int[] me = UUIDUtil.uuidToIntArray(m.getUUID());
		for (Tag t : root.getCompoundOrEmpty("server_data").getListOrEmpty("rewarded_players")) {
			if (t instanceof IntArrayTag a && java.util.Arrays.equals(a.getAsIntArray(), me)) {
				sound("block.vault.reject_rewarded_player", p);
				Events.add("this vault has already given you its reward", null);
				return;
			}
		}
		if (!creative && Inventory.get(slot).is(key.getItem())) {
			Inventory.adjust(slot, -wanted.getCount());
		}
		// VaultBlockEntity.Server.unlock: the reward goes into the vault's items_to_eject and the vault turns to
		// unlocking; its own tick then opens the shutter and throws the items out one at a time (VaultState). /loot can't
		// write block data, so the roll goes into a chest minecart's slots inside the vault, and from there into the list.
		String cart = "@e[type=minecraft:chest_minecart,tag=mc2p_vault,limit=1,sort=nearest,x=" + (p.getX() + 0.5) + ",y=" + p.getY() + ",z=" + (p.getZ() + 0.5) + ",distance=..2]";
		Avatar.send(String.format(Locale.ROOT, "summon minecraft:chest_minecart %.1f %d %.1f {Tags:[\"mc2p_vault\"],NoGravity:1b,Invulnerable:1b,Silent:1b}",
			p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
		Avatar.send(String.format(Locale.ROOT, "execute as %s positioned %.1f %.1f %.1f run loot replace entity %s container.0 27 loot %s",
			m.getUUID(), p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, cart, table));
		Avatar.send("data modify block " + xyz(p) + " server_data.items_to_eject set from entity " + cart + " Items");
		Avatar.send("execute store result block " + xyz(p) + " server_data.total_ejections_needed int 1 run data get block " + xyz(p) + " server_data.items_to_eject");
		Avatar.send("data modify block " + xyz(p) + " shared_data.display_item set from block " + xyz(p) + " server_data.items_to_eject[0]");
		Avatar.send("data modify entity " + cart + " Items set value []");
		Avatar.send(String.format(Locale.ROOT, "tp %s %.1f -1000 %.1f", cart, p.getX() + 0.5, p.getZ() + 0.5)); // below the world it's discarded (Entity.onBelowWorld), no drops
		Avatar.send(String.format(Locale.ROOT, "data modify block %s server_data.rewarded_players append value [I;%d,%d,%d,%d]", xyz(p), me[0], me[1], me[2], me[3]));
		BlockState now = level.getBlockState(p);
		Avatar.send("setblock " + xyz(p) + " " + net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(
			now.setValue(VaultBlock.STATE, VaultState.UNLOCKING))); // the same block: its block entity stays
		sound("block.vault.insert_item", p); // VaultState.UNLOCKING.onEnter
		Events.add("the vault takes the key and starts throwing out its reward", null);
	}
}
