package mc2p.hub;

import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerSkinWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.component.ResolvableProfile;
import org.jspecify.annotations.Nullable;

/**
 * (MC)²P's settings screen, from the title screen's (MC)²P button or /mc2p config (since 2026-12-15): the lead
 * mannequin's name (a preset or your own), its skin (the default look, a player's skin by username, or one of the
 * game's built-in skins) and its chat tag's color (the name's own, or a custom one), with the tag as chat shows it and a
 * preview of the mannequin on the right you can turn by dragging. A player's skin is looked up by the game's own
 * profile lookup, the same one a player head uses.
 */
public final class ConfigScreen extends Screen {
	private static final String CUSTOM = "Custom";
	private static final String SKIN_DEFAULT = "Default", SKIN_PLAYER = "A player's skin";
	private static final int LABEL = 0xFFA0A0A0, ERROR = 0xFFFF6060;

	private final @Nullable Screen parent;
	private CycleButton<String> nameButton, skinButton;
	private CycleButton<Boolean> modelButton, colorButton, nameTagButton;
	private EditBox customName, playerName, hex;
	private Button done;
	private Supplier<PlayerSkin> lookup = () -> DefaultPlayerSkin.getDefaultSkin();
	private String lookupKey = "";
	private long changedAt;

	public ConfigScreen(@Nullable Screen parent) {
		super(Component.literal("(MC)²P settings"));
		this.parent = parent;
	}

	/** An entry's text color: the field's own, or red while what's typed isn't valid. */
	private static final int TEXT = -2039584;

	private int top() {
		return Math.max(30, height / 2 - 90);
	}

	@Override
	protected void init() {
		int left = width / 2 - 160, top = top();
		Settings.Skin s = Settings.skin();
		String n = Settings.name();
		String preset = List.of(Settings.PRESETS).contains(n) ? n : CUSTOM;

		List<String> names = new ArrayList<>(List.of(Settings.PRESETS));
		names.add(CUSTOM);
		nameButton = addRenderableWidget(CycleButton.builder(Component::literal, preset).withValues(names)
			.create(left, top, 150, 20, Component.literal("Name"), (b, v) -> changed()));
		nameButton.setTooltip(Tooltip.create(Component.literal(
			"What the mannequin is called, and the name you address it by in chat (\"Claude, ...\"). Helpers are called "
				+ "subagent_<model>_<n> under Claude Code and subagent_<n> elsewhere.")));
		customName = addRenderableWidget(new EditBox(font, left, top, 150, 20, Component.literal("Custom name")));
		customName.setMaxLength(16);
		customName.setValue(preset.equals(CUSTOM) ? n : "");
		customName.setHint(Component.literal("Your agent's name"));
		customName.setTooltip(Tooltip.create(Component.literal("1 to 16 letters, digits, spaces, _ . -")));
		customName.setResponder(v -> changed());

		List<String> skins = new ArrayList<>(List.of(SKIN_DEFAULT, SKIN_PLAYER));
		for (String b : Settings.BUILT_IN) {
			skins.add(cap(b));
		}
		String skinNow = switch (s.kind()) {
			case DEFAULT -> SKIN_DEFAULT;
			case PLAYER -> SKIN_PLAYER;
			case BUILT_IN -> cap(s.builtIn());
		};
		skinButton = addRenderableWidget(CycleButton.builder(Component::literal, skinNow).withValues(skins)
			.create(left, top, 150, 20, Component.literal("Skin"), (b, v) -> changed()));
		playerName = addRenderableWidget(new EditBox(font, left, top, 150, 20, Component.literal("Player's username")));
		playerName.setMaxLength(16);
		playerName.setValue(s.player());
		playerName.setHint(Component.literal("A player's username"));
		playerName.setTooltip(Tooltip.create(Component.literal(
			"Looked up online by the game, the way a player head's skin is. 3 to 16 letters, digits or _.")));
		playerName.setResponder(v -> changed());
		modelButton = addRenderableWidget(CycleButton.builder(v -> Component.literal(v ? "Slim" : "Wide"), s.slim())
			.withValues(List.of(false, true))
			.create(left, top, 150, 20, Component.literal("Arms"), (b, v) -> changed()));

		colorButton = addRenderableWidget(CycleButton.builder(v -> Component.literal(v ? "Custom" : "Default"), !Settings.customColor().isEmpty())
			.withValues(List.of(false, true))
			.create(left, top, 150, 20, Component.literal("Chat color"), (b, v) -> changed()));
		colorButton.setTooltip(Tooltip.create(Component.literal(
			"The color of its [name] tag in chat. Default: each name's own (Claude #D97757, ChatGPT #74AA9C, Gemini #3388FF, "
				+ "Grok #121212, any other name aqua).")));
		hex = addRenderableWidget(new EditBox(font, left, top, 150, 20, Component.literal("Color")));
		hex.setMaxLength(7);
		hex.setValue(Settings.customColor().isEmpty() ? Settings.defaultColor(n) : Settings.customColor());
		hex.setHint(Component.literal("#RRGGBB"));
		hex.setTooltip(Tooltip.create(Component.literal("Six hex digits, like #3388FF")));
		hex.setResponder(v -> changed());
		nameTagButton = addRenderableWidget(CycleButton.builder(v -> Component.literal(v ? "Chat color" : "White"), Settings.colorNameTag())
			.withValues(List.of(false, true))
			.create(left, top, 150, 20, Component.literal("Name tag"), (b, v) -> changed()));
		nameTagButton.setTooltip(Tooltip.create(Component.literal(
			"The name above the mannequin's head: white, as a player's is, or in its chat color. Death messages and "
				+ "advancement lines show the name the same way.")));

		// As tall as fits between the tag above it and the buttons below, 150 at most.
		int previewH = Math.min(150, height - 36 - (top + 8));
		PlayerSkinWidget preview = new PlayerSkinWidget(previewH * 11 / 15, previewH, minecraft.getEntityModels(), () -> lookup.get());
		preview.setPosition(width / 2 + 40, top + 8);
		addRenderableWidget(preview);

		done = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> save())
			.bounds(width / 2 - 154, height - 28, 150, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
			.bounds(width / 2 + 4, height - 28, 150, 20).build());
		changed();
		refreshLookup(true);
	}

	private static String cap(String s) {
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	/** The name the screen would save, or null when the custom one isn't valid. */
	private @Nullable String chosenName() {
		String v = nameButton.getValue();
		if (!v.equals(CUSTOM)) {
			return v;
		}
		String c = customName.getValue().strip();
		return Settings.validName(c) ? c : null;
	}

	/** The skin the screen would save, or null when the username isn't valid. */
	private Settings.@Nullable Skin chosenSkin() {
		String v = skinButton.getValue();
		if (v.equals(SKIN_DEFAULT)) {
			return Settings.Skin.DEFAULT;
		}
		if (v.equals(SKIN_PLAYER)) {
			String p = playerName.getValue().strip();
			return Settings.validPlayer(p) ? new Settings.Skin(Settings.Kind.PLAYER, p, "steve", false) : null;
		}
		return new Settings.Skin(Settings.Kind.BUILT_IN, "", v.toLowerCase(Locale.ROOT), modelButton.getValue());
	}

	/** "" for the name's own color, "#RRGGBB" for a custom one, or null when the custom one isn't a color. */
	private @Nullable String chosenColor() {
		return colorButton.getValue() ? Settings.normalizeColor(hex.getValue()) : "";
	}

	private void changed() {
		if (done == null) {
			return;
		}
		customName.setVisible(nameButton.getValue().equals(CUSTOM));
		playerName.setVisible(skinButton.getValue().equals(SKIN_PLAYER));
		modelButton.setVisible(!skinButton.getValue().equals(SKIN_PLAYER) && !skinButton.getValue().equals(SKIN_DEFAULT));
		hex.setVisible(colorButton.getValue());
		layout();
		boolean nameOk = chosenName() != null, skinOk = chosenSkin() != null, colorOk = chosenColor() != null;
		customName.setTextColor(nameOk ? TEXT : ERROR);
		playerName.setTextColor(skinOk ? TEXT : ERROR);
		hex.setTextColor(colorOk ? TEXT : ERROR);
		done.active = nameOk && skinOk && colorOk;
		changedAt = System.currentTimeMillis();
	}

	/**
	 * Stacks the left column: each field shown sits right under its button, and the rows below move down for it. An
	 * invalid entry turns red, with what it takes in its tooltip, so the column needs no hint lines.
	 */
	private void layout() {
		int y = top();
		nameButton.setY(y);
		y += 22;
		if (customName.isVisible()) {
			customName.setY(y);
			y += 22;
		}
		y += 6;
		skinButton.setY(y);
		y += 22;
		if (playerName.isVisible()) {
			playerName.setY(y);
			y += 22;
		} else if (modelButton.isVisible()) {
			modelButton.setY(y);
			y += 22;
		}
		y += 6;
		colorButton.setY(y);
		y += 22;
		if (hex.isVisible()) {
			hex.setY(y);
			y += 22;
		}
		nameTagButton.setY(y);
	}

	/**
	 * Points the preview at the chosen skin. A username is looked up only once typing has paused for 0.6 s, so typing
	 * one doesn't look up every prefix of it.
	 */
	private void refreshLookup(boolean now) {
		Settings.Skin s = chosenSkin();
		String key = s == null ? "" : Settings.profileSnbt(s);
		if (key.equals(lookupKey) || s == null) {
			return;
		}
		if (!now && s.kind() == Settings.Kind.PLAYER && System.currentTimeMillis() - changedAt < 600) {
			return;
		}
		lookupKey = key;
		ResolvableProfile profile = s.kind() == Settings.Kind.DEFAULT ? Mannequin.DEFAULT_PROFILE
			: ResolvableProfile.CODEC.parse(JsonOps.INSTANCE, Settings.profileJson(s)).result().orElse(Mannequin.DEFAULT_PROFILE);
		lookup = minecraft.playerSkinRenderCache().createSkinLookup(profile);
	}

	@Override
	public void tick() {
		refreshLookup(false);
	}

	private void save() {
		String n = chosenName();
		Settings.Skin s = chosenSkin();
		String c = chosenColor();
		if (n != null && s != null && c != null) {
			Settings.set(n, s, c, nameTagButton.getValue());
		}
		onClose();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		super.extractRenderState(graphics);
		int left = width / 2 - 160, top = top();
		graphics.centeredText(font, title, width / 2, 15, -1);
		// The tag as chat shows it: in its color, on chat's half-dark background.
		String n = chosenName();
		String c = chosenColor();
		String shown = c == null ? null : c.isEmpty() ? Settings.defaultColor(n != null ? n : "") : c;
		String tag = "[" + (n != null ? n : "?") + "]";
		int cx = width / 2 + 40 + Math.min(150, height - 36 - (top + 8)) * 11 / 30, w = font.width(tag);
		graphics.fill(cx - w / 2 - 3, top - 5, cx + w / 2 + 3, top + 6, 0x80000000);
		graphics.text(font, tag, cx - w / 2, top - 3, shown != null ? 0xFF000000 | Integer.parseInt(shown.substring(1), 16) : -1);
	}
}
