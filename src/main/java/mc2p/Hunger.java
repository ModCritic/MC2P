package mc2p;

import java.util.Locale;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.food.FoodProperties;

/**
 * A player's hunger, imitated: in vanilla the food system (FoodData) and the healing it drives belong
 * to Player alone, so a mannequin has neither. Same numbers as vanilla's FoodData: exhaustion piles
 * up from sprinting, jumping, attacking, mining and being hurt; every 4 points cost saturation, then
 * food. Fed well it heals (1 point per 80 ticks at 18+ food, faster while saturated); at 0 food it
 * starves down to the difficulty's limit.
 */
public final class Hunger {
	static int food = 20;
	static float saturation = 5f, exhaustion;
	private static int timer;
	private static float lastHealth = -1;

	private Hunger() {}

	public static void exhaust(float amount) {
		exhaustion = Math.min(40f, exhaustion + amount);
	}

	public static void eat(FoodProperties f) {
		food = Math.min(20, food + f.nutrition());
		saturation = Math.min(food, saturation + f.saturation());
	}

	static void reset() {
		food = 20;
		saturation = 5f;
		exhaustion = 0;
		timer = 0;
		lastHealth = -1;
	}

	static void tick(Mannequin m, boolean creative, Difficulty difficulty) {
		float health = m.getHealth();
		if (lastHealth >= 0 && health < lastHealth) {
			exhaust(0.1f); // damage's default food exhaustion
		}
		lastHealth = health;
		if (creative || difficulty == Difficulty.PEACEFUL) {
			return;
		}
		while (exhaustion >= 4f) {
			exhaustion -= 4f;
			if (saturation > 0) {
				saturation = Math.max(saturation - 1f, 0f);
			} else {
				food = Math.max(food - 1, 0);
			}
		}
		float max = m.getMaxHealth();
		timer++;
		if (saturation > 0 && health < max && food >= 20) {
			if (timer >= 10) {
				float heal = Math.min(saturation, 6f);
				setHealth(m, Math.min(max, health + heal / 6f));
				exhaust(heal);
				timer = 0;
			}
		} else if (food >= 18 && health < max) {
			if (timer >= 80) {
				setHealth(m, Math.min(max, health + 1f));
				exhaust(6f);
				timer = 0;
			}
		} else if (food <= 0) {
			if (timer >= 80) {
				if (health > 10f || difficulty == Difficulty.HARD || health > 1f && difficulty == Difficulty.NORMAL) {
					Avatar.send("damage " + m.getUUID() + " 1 minecraft:starve");
				}
				timer = 0;
			}
		} else {
			timer = 0;
		}
	}

	private static void setHealth(Mannequin m, float health) {
		Avatar.send(String.format(Locale.ROOT, "data modify entity %s Health set value %.2ff", m.getUUID(), health));
	}

	static String describe() {
		return String.format(Locale.ROOT, "%d/20 (saturation %.1f)", food, saturation);
	}
}
