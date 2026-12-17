package mc2p;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.entity.animal.feline.Cat;
import net.minecraft.world.entity.animal.frog.Frog;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.animal.turtle.Turtle;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.cubemob.SulfurCube;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Items used on mobs, copying each species' mobInteract for a player and
 * changing the world only through commands. Vanilla sets these up only for a Player (love, taming, leashing by hand),
 * but what they leave behind is plain mob data any owner can have: InLove starts vanilla's own breeding AI, Owner
 * makes a pet follow and defend the mannequin (TamableAnimal's owner is any living entity), a leash can hang from it.
 */
final class MobUses {
	private static final RandomSource RAND = RandomSource.create();
	/** Animals the mannequin put in love: entity id to when, for telling its breeding apart from anyone else's. */
	static final Map<Integer, Long> LOVED = new HashMap<>();
	/** Babies already around (or already counted), so only a new one counts as the loved animal's. */
	private static final java.util.Set<Integer> KNOWN_BABIES = new java.util.HashSet<>();
	/** Zombie villagers it started curing: entity id to the spot it was last seen. */
	private static final Map<Integer, Vec3> CURING = new HashMap<>();

	private MobUses() {}

	private static String id(Entity e) {
		return e.getUUID().toString();
	}

	private static String uuidNbt(java.util.UUID u) {
		int[] a = UUIDUtil.uuidToIntArray(u);
		return "[I;" + a[0] + "," + a[1] + "," + a[2] + "," + a[3] + "]";
	}

	private static void sound(SoundEvent s, Entity at) {
		Avatar.send(String.format(Locale.ROOT, "playsound %s neutral @a %.2f %.2f %.2f", s.location(), at.getX(), at.getY(), at.getZ()));
	}

	private static void particles(String kind, Entity e, int n) {
		Avatar.send(String.format(Locale.ROOT, "particle minecraft:%s %.2f %.2f %.2f 0.4 0.3 0.4 0.02 %d", kind, e.getX(), e.getY() + e.getBbHeight() * 0.7,
			e.getZ(), n));
	}

	private static void useOne(boolean creative) {
		if (!creative) {
			Inventory.adjust(Inventory.selected(), -1);
		}
	}

	/** The interaction trigger, a few ticks on, when the client has the mob as the use left it (a wolf's mended armor). */
	private static void interacted(Entity e, ItemStack item) {
		ItemStack i = item.copy();
		Actions.later(4, () -> Advancements.interactedWith(e, i));
	}

	/**
	 * One item from the slot the use started from, for a use the server confirms later: by then [slot] may have picked
	 * another slot, and taking from Inventory.selected() would take that one's item instead.
	 */
	private static void useOneFrom(int slot, ItemStack used, boolean creative) {
		if (!creative && Inventory.get(slot).is(used.getItem())) {
			Inventory.adjust(slot, -1);
		}
	}

	/** ExecuteCommand.createNumericConditionalHandler: a passing `if data` answers pass_count, a failing `unless data` fail_count. */
	private static final Set<String> PASSED = Set.of("commands.execute.conditional.pass", "commands.execute.conditional.pass_count");
	private static final Set<String> TEST_REPLIES = Set.of("commands.execute.conditional.pass", "commands.execute.conditional.pass_count",
		"commands.execute.conditional.fail", "commands.execute.conditional.fail_count", "argument.entity.notfound.entity");

	/**
	 * Asks the server each test, then runs yes if any passed, no otherwise. Each test is one condition with no `run`
	 * (`execute if data entity <uuid> <path>`), which always answers "Test passed" or "Test failed". A chain of two
	 * conditions says nothing when the first fails (its fork comes up empty), and the waiter left over would take
	 * another test's answer. The action itself goes out with its own guard, by the caller.
	 * Waiting on the action's reply instead ("Modified entity data") doesn't work (found 2026-12-02): when the test fails the server says
	 * nothing, and the next of the mod's own commands with that reply (an equipment change from [slot]) stands in for
	 * it. A golden apple the zombie villager never took then used up the splash potion selected after it.
	 */
	private static void ifServer(java.util.List<String> tests, Runnable yes, Runnable no) {
		java.util.List<java.util.concurrent.CompletableFuture<Component>> answers = new java.util.ArrayList<>();
		for (String t : tests) {
			answers.add(Feedback.expectAlways(TEST_REPLIES, 3000));
			Avatar.send(t);
		}
		java.util.concurrent.CompletableFuture.allOf(answers.stream().map(f -> f.exceptionally(e -> null)).toArray(java.util.concurrent.CompletableFuture[]::new))
			.whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
				boolean passed = answers.stream().map(f -> f.getNow(null)).anyMatch(r -> r != null
					&& BlockUses.first(r).getContents() instanceof TranslatableContents tc && PASSED.contains(tc.getKey()));
				(passed ? yes : no).run();
			}));
	}

	/** Right click on a mob with what's in hand. Null when this item does nothing to it here. */
	static @Nullable String use(Mannequin m, ClientLevel level, ItemStack held, Entity target, boolean creative) {
		ItemStack used = held.copyWithCount(1);
		String who = Body.who(target);

		// Equippable.equipOnTarget: a saddle goes on a grown pig or strider that has none (Pig/Strider.canUseSlot). The
		// server plays the mob's own saddle sound when the slot changes (LivingEntity.onEquipItem).
		if (held.is(Items.SADDLE) && (target instanceof net.minecraft.world.entity.animal.pig.Pig || target instanceof net.minecraft.world.entity.monster.Strider)
				&& target instanceof net.minecraft.world.entity.Mob mob && !mob.isBaby() && !mob.isSaddled() && mob.isAlive()) {
			Avatar.send("item replace entity " + id(target) + " saddle with minecraft:saddle");
			useOne(creative);
			interacted(target, used);
			return "put the saddle on " + who;
		}

		// Mob.checkAndHandleImportantInteractions: a lead ties it to you, or unties it.
		if (held.is(Items.LEAD) && target instanceof Leashable l) {
			if (l.isLeashed() && l.getLeashHolder() == m) {
				Avatar.send("data remove entity " + id(target) + " leash");
				Avatar.send(String.format(Locale.ROOT, "summon item %.2f %.2f %.2f {Item:{id:\"minecraft:lead\",count:1}}", target.getX(), target.getY() + 0.5, target.getZ()));
				return "untied " + who;
			}
			if (!l.isLeashed() && l.canBeLeashed()) {
				Avatar.send("data merge entity " + id(target) + " {leash:{UUID:" + uuidNbt(m.getUUID()) + "}}");
				sound(net.minecraft.sounds.SoundEvents.LEAD_TIED, target);
				useOne(creative);
				interacted(target, used);
				return "tied a lead to " + who;
			}
		}

		// Bucketable.bucketMobPickup: a water bucket takes a fish, axolotl or tadpole, with its looks.
		if (held.is(Items.WATER_BUCKET) && target instanceof net.minecraft.world.entity.Bucketable b && target.isAlive()) {
			ItemStack filled = b.getBucketItemStack();
			b.saveToBucketTag(filled);
			Avatar.send("tp " + id(target) + " " + target.getX() + " -1000 " + target.getZ()); // gone, as discard() would leave it
			sound(b.getPickupSound(), target);
			if (!creative) {
				Inventory.useUpHeld(filled);
			} else {
				Inventory.addNew(filled, Inventory.snbt(filled));
			}
			Advancements.filledBucket(filled);
			return "scooped " + who + " into the bucket";
		}

		// Taming (Wolf, Cat, Parrot, AbstractNautilus mobInteract): one of the food per try, and the species' odds.
		if (target instanceof TamableAnimal ta && !ta.isTame() || target instanceof AbstractNautilus n && !n.isTame()) {
			int odds = target instanceof Wolf w ? (held.is(Items.BONE) && !w.isAngry() ? 3 : 0)
				: target instanceof Cat c ? (c.isFood(held) ? 3 : 0)
				: target instanceof Parrot ? (held.is(ItemTags.PARROT_FOOD) ? 10 : 0)
				: target instanceof AbstractNautilus an ? (an.isFood(held) ? 3 : 0) : 0;
			if (odds > 0) {
				useOne(creative);
				interacted(target, used);
				if (RAND.nextInt(odds) == 0) {
					boolean sits = target instanceof Wolf || target instanceof Cat;
					Avatar.send("data merge entity " + id(target) + " {Owner:" + uuidNbt(m.getUUID()) + (sits ? ",Sitting:1b" : "") + "}");
					particles("heart", target, 7);
					Actions.later(4, () -> Advancements.tamed(target));
					return "tamed " + who + "! it's yours now" + (sits ? " (sitting)" : "");
				}
				particles("smoke", target, 7);
				return who + " didn't take to you this time (it ate the " + Inventory.name(used) + ")";
			}
		}

		// Wolf.mobInteract for its owner: shears take its armor off, wolf armor goes on, a scute mends the armor.
		if (target instanceof Wolf w && w.isTame() && w.getOwner() == m) {
			ItemStack body = w.getItemBySlot(EquipmentSlot.BODY);
			if (held.is(Items.SHEARS) && !body.isEmpty()) {
				java.util.UUID drop = java.util.UUID.randomUUID();
				Avatar.send(String.format(Locale.ROOT, "summon item %.2f %.2f %.2f {UUID:%s,Item:{id:\"minecraft:stone\",count:1}}", w.getX(), w.getY() + 0.5, w.getZ(), uuidNbt(drop)));
				Avatar.send("data modify entity " + drop + " Item set from entity " + id(w) + " equipment.body");
				Avatar.send("item replace entity " + id(w) + " armor.body with air");
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.armor.unequip_wolf neutral @a %.2f %.2f %.2f", w.getX(), w.getY(), w.getZ()));
				if (!creative) {
					Inventory.damageHeld(1, level);
				}
				Advancements.shearedEquipment(w, body.copy());
				return "sheared the armor off " + who;
			}
			if (held.is(Items.WOLF_ARMOR) && body.isEmpty() && !w.isBaby()) {
				Avatar.send("item replace entity " + id(w) + " armor.body from entity " + m.getUUID() + " weapon.mainhand");
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.armor.equip_wolf neutral @a %.2f %.2f %.2f", w.getX(), w.getY(), w.getZ()));
				useOne(creative);
				interacted(w, used);
				return "put wolf armor on " + who;
			}
			if (held.is(Items.ARMADILLO_SCUTE) && body.is(Items.WOLF_ARMOR) && body.isDamaged()) {
				int left = Math.max(0, body.getDamageValue() - (int) (body.getMaxDamage() * 0.125F)); // Wolf.mobInteract's repair
				Avatar.send("data modify entity " + id(w) + " equipment.body.components.\"minecraft:damage\" set value " + left);
				Avatar.send(String.format(Locale.ROOT, "playsound minecraft:item.armor.repair_wolf neutral @a %.2f %.2f %.2f", w.getX(), w.getY(), w.getZ()));
				useOne(creative);
				interacted(w, used);
				return "mended " + who + "'s armor (" + (body.getMaxDamage() - left) + "/" + body.getMaxDamage() + ")";
			}
		}

		// Armadillo.mobInteract with a brush: a scute comes off (Armadillo.brushOffScute), the brush takes 16 wear.
		if (target instanceof Armadillo a && held.is(Items.BRUSH) && !a.isBaby()) {
			Avatar.send(String.format(Locale.ROOT, "loot spawn %.2f %.2f %.2f loot minecraft:brush/armadillo", a.getX(), a.getY() + 0.3, a.getZ()));
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.armadillo.brush neutral @a %.2f %.2f %.2f", a.getX(), a.getY(), a.getZ()));
			if (!creative) {
				Inventory.damageHeld(16, level);
			}
			interacted(a, used);
			return "brushed a scute off " + who;
		}

		// Sheep (Shearable): its wool from the shearing loot table, and it's sheared.
		if (target instanceof Sheep s && held.is(Items.SHEARS) && !s.isSheared() && !s.isBaby()) {
			Avatar.send(String.format(Locale.ROOT, "loot spawn %.2f %.2f %.2f loot minecraft:shearing/sheep/%s", s.getX(), s.getY() + 0.8, s.getZ(), s.getColor().getName()));
			Avatar.send("data merge entity " + id(s) + " {Sheared:1b}");
			Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.sheep.shear neutral @a %.2f %.2f %.2f", s.getX(), s.getY(), s.getZ()));
			if (!creative) {
				Inventory.damageHeld(1, level);
			}
			interacted(s, used);
			return "sheared " + who;
		}

		// ZombieVillager.mobInteract: a golden apple on one weakened by a splash potion starts the cure (3-5 minutes).
		if (target instanceof ZombieVillager zv && held.is(Items.GOLDEN_APPLE)) {
			int time = 3600 + RAND.nextInt(2401);
			int slot = Inventory.selected();
			String weak = "execute if data entity " + id(zv) + " active_effects[{id:\"minecraft:weakness\"}]";
			ifServer(java.util.List.of(weak),
				() -> {
					Avatar.send(weak + " run data merge entity " + id(zv) + " {ConversionTime:" + time + ",ConversionPlayer:" + uuidNbt(m.getUUID()) + "}");
					useOneFrom(slot, used, creative);
					CURING.put(zv.getId(), zv.position());
					Avatar.send(String.format(Locale.ROOT, "playsound minecraft:entity.zombie_villager.cure hostile @a %.2f %.2f %.2f", zv.getX(), zv.getY(), zv.getZ()));
					Events.add(who + " is starting to shake: the cure has begun (it takes 3-5 minutes)", null);
					Advancements.interactedWith(zv, used);
				},
				() -> Events.add(who + " didn't take the apple: it has to be weakened first (a splash potion of weakness)", null));
			return "offered the golden apple to " + who;
		}

		// A sulfur cube swallows an item it can hold (SulfurCube.mobInteract).
		if (target instanceof SulfurCube sc && !sc.isBaby() && sc.getItemBySlot(EquipmentSlot.BODY).isEmpty() && held.is(ItemTags.SULFUR_CUBE_SWALLOWABLE)) {
			Avatar.send("item replace entity " + id(sc) + " armor.body from entity " + m.getUUID() + " weapon.mainhand");
			Avatar.send("item modify entity " + id(sc) + " armor.body {function:\"minecraft:set_count\",count:1}");
			useOne(creative);
			interacted(sc, used);
			return who + " swallowed the " + Inventory.name(used);
		}

		// Animal.mobInteract: food makes an adult ready to breed (if it isn't in love or resting since its last baby) and
		// hurries a baby along by a tenth of the time it has left.
		if (target instanceof Animal an && an.isFood(held) && !(an instanceof Parrot)) {
			boolean needsTame = an instanceof TamableAnimal ta2 && !ta2.isTame() || an instanceof net.minecraft.world.entity.animal.equine.AbstractHorse h && !h.isTamed()
				|| an instanceof AbstractNautilus n2 && !n2.isTame();
			if (an.isBaby()) {
				Feedback.expect("commands.data.entity.query", 1500).thenAccept(r -> Minecraft.getInstance().execute(() -> {
					try {
						int age = Integer.parseInt(((Component) ((TranslatableContents) BlockUses.first(r).getContents()).getArgs()[1]).getString().trim());
						int sooner = (int) (-age / 20 * 0.1F) * 20; // AgeableMob.getSpeedUpSecondsWhenFeeding
						Avatar.send("data merge entity " + id(an) + " {Age:" + Math.min(0, age + sooner) + "}");
					} catch (Exception e) {
						Mc2pClient.LOG.warn("mc2p: couldn't read a baby's age", e);
					}
				}));
				Avatar.send("data get entity " + id(an) + " Age");
				particles("happy_villager", an, 5);
				useOne(creative);
				interacted(an, used);
				return "fed " + who + " (babies grow up a little faster)";
			}
			if (needsTame) {
				return null;
			}
			// Age 0 and not in love (Animal.mobInteract). A kind that can't be a baby (frogs) saves no Age at all
			// (AgeableMob.addAdditionalSaveData), which counts as 0.
			int slot = Inventory.selected();
			LOVED.put(an.getId(), System.currentTimeMillis()); // from the feeding on, Mobs won't poke it out of love
			String ready = "execute if data entity " + id(an) + (((mc2p.mixin.AgeableMobAccessor) an).mc2p$canBeABaby() ? " {Age:0,InLove:0}" : " {InLove:0}");
			ifServer(java.util.List.of(ready),
				() -> {
					Avatar.send(ready + " run data merge entity " + id(an) + " {InLove:600}");
					if (held.getItem() instanceof net.minecraft.world.item.MobBucketItem && !creative) {
						if (Inventory.selected() == slot && Inventory.held().is(held.getItem())) {
							Inventory.useUpHeld(new ItemStack(Items.WATER_BUCKET)); // Animal.usePlayerItem: an axolotl's fish bucket comes back as water
						}
					} else {
						useOneFrom(slot, used, creative);
					}
					LOVED.put(an.getId(), System.currentTimeMillis());
					for (Entity x : level.getEntities(an, an.getBoundingBox().inflate(10), x -> x instanceof Animal b && b.isBaby())) {
						KNOWN_BABIES.add(x.getId());
					}
					particles("heart", an, 7);
					Events.add(who + " is in love: it'll look for a partner of its kind that is too", null);
					Advancements.interactedWith(an, used);
				},
				() -> {
					// Failed, or no answer in 3 s under load. Either way a baby it has soon is the mannequin's doing, so keep it
					// on the list (no food was used up).
					LOVED.putIfAbsent(an.getId(), System.currentTimeMillis());
					Events.add(who + " didn't take it (already in love, or rested less than 5 minutes since its last baby)", null);
				});
			return "offered " + Inventory.name(used) + " to " + who;
		}
		return null;
	}

	// ---- what comes of it ----

	/**
	 * A baby or an egg turning up near an animal the mannequin put in love in the last 40 s: vanilla's breeding AI did its
	 * work (Animal.finalizeSpawnChildFromBreeding, Turtle's egg, Sniffer's egg item). The partner is the nearest other
	 * adult of a kind it can breed with; one parent loved by the mannequin is enough, as in vanilla.
	 */
	static void onEntityLoad(Entity e) {
		long now = System.currentTimeMillis();
		LOVED.values().removeIf(t -> now - t > 40_000);
		ClientLevel level = Minecraft.getInstance().level;
		if (LOVED.isEmpty() || level == null) {
			return;
		}
		if (e instanceof Animal baby) {
			// The baby flag arrives in the entity's data just after it loads: look a couple of ticks on.
			Actions.later(2, () -> {
				if (!baby.isBaby()) {
					return;
				}
				Animal parent = lovedNear(level, baby, k -> k.getType() == baby.getType() || baby.getType() == net.minecraft.world.entity.EntityTypes.MULE
					&& (k.getType() == net.minecraft.world.entity.EntityTypes.HORSE || k.getType() == net.minecraft.world.entity.EntityTypes.DONKEY));
				if (parent != null && KNOWN_BABIES.add(baby.getId())) {
					Animal partner = partnerOf(level, parent);
					LOVED.remove(parent.getId());
					Advancements.bred(parent, partner, baby);
				}
			});
		} else if (e instanceof ItemEntity item) {
			Actions.later(2, () -> {
				if (item.getItem().is(Items.SNIFFER_EGG)) {
					Animal parent = lovedNear(level, item, k -> k instanceof Sniffer);
					if (parent != null) {
						LOVED.remove(parent.getId());
						Advancements.bred(parent, partnerOf(level, parent), null);
					}
				}
			});
		}
	}

	/** Each tick: turtles carrying an egg after the mannequin's love, frogs in love polled for their pregnancy. */
	static void tick(ClientLevel level) {
		if (LOVED.isEmpty()) {
			return;
		}
		// Every half second, a new baby beside a loved animal: sturdier than the entity load alone, whose baby flag can
		// arrive later than the check under load.
		if (level.getGameTime() % 10 == 0) {
			for (var en : new HashMap<>(LOVED).entrySet()) {
				if (level.getEntity(en.getKey()) instanceof Animal a && !(a instanceof Turtle) && !(a instanceof Frog) && !(a instanceof Sniffer)) {
					for (Entity x : level.getEntities(a, a.getBoundingBox().inflate(6), x -> x instanceof Animal b && b.isBaby() && !KNOWN_BABIES.contains(x.getId()))) {
						boolean kin = x.getType() == a.getType() || x.getType() == net.minecraft.world.entity.EntityTypes.MULE;
						if (kin) {
							KNOWN_BABIES.add(x.getId());
							LOVED.remove(en.getKey());
							Advancements.bred(a, partnerOf(level, a), x);
							break;
						}
					}
				}
			}
		}
		for (var en : new HashMap<>(LOVED).entrySet()) {
			Entity e = level.getEntity(en.getKey());
			if (e instanceof Turtle t && t.hasEgg()) {
				LOVED.remove(en.getKey());
				Advancements.bred(t, partnerOf(level, t), null);
			} else if (e instanceof Frog f && System.currentTimeMillis() % 1000 < 50) {
				// A pregnant frog keeps the is_pregnant memory until it lays (FrogAi); only the server knows.
				Feedback.expectAny(Set.of("commands.data.entity.query", "arguments.nbtpath.nothing_found"), 1500).thenAccept(r -> Minecraft.getInstance().execute(() -> {
					if (BlockUses.first(r).getContents() instanceof TranslatableContents tc && tc.getKey().equals("commands.data.entity.query")
						&& LOVED.remove(f.getId()) != null) {
						Advancements.bred(f, partnerOf(level, f), null);
					}
				}));
				Avatar.send("data get entity " + id(f) + " Brain.memories.\"minecraft:is_pregnant\"");
			}
		}
	}

	private static @Nullable Animal lovedNear(ClientLevel level, Entity near, java.util.function.Predicate<Animal> kind) {
		Animal best = null;
		double bestD = 36;
		for (var en : LOVED.entrySet()) {
			if (level.getEntity(en.getKey()) instanceof Animal a && kind.test(a) && a.distanceToSqr(near) < bestD) {
				bestD = a.distanceToSqr(near);
				best = a;
			}
		}
		return best;
	}

	private static @Nullable Animal partnerOf(ClientLevel level, Animal parent) {
		Animal best = null;
		double bestD = 64;
		for (Entity x : level.getEntities(parent, parent.getBoundingBox().inflate(8), x -> x instanceof Animal a && !a.isBaby())) {
			if (parent.canMate((Animal) x) || x.getType() == parent.getType()) {
				if (x.distanceToSqr(parent) < bestD) {
					bestD = x.distanceToSqr(parent);
					best = (Animal) x;
				}
			}
		}
		return best;
	}

	/** A zombie villager the mannequin was curing turned back: a villager stands where it was. */
	static void onVillagerLoad(Entity e) {
		if (!(e instanceof Villager v) || CURING.isEmpty()) {
			return;
		}
		// Mob.convertTo adds the villager before the zombie villager goes: look a couple of ticks on.
		Actions.later(3, () -> {
			ClientLevel level = Minecraft.getInstance().level;
			for (var en : new HashMap<>(CURING).entrySet()) {
				if (en.getValue().distanceTo(v.position()) < 16 && !(level.getEntity(en.getKey()) instanceof ZombieVillager zv && zv.isAlive())) {
					CURING.remove(en.getKey());
					Advancements.cured(v);
					return;
				}
			}
		});
	}

	/** Zombie villagers being cured move; keep their last spot. */
	static void tickCuring(ClientLevel level) {
		for (var en : CURING.entrySet()) {
			if (level.getEntity(en.getKey()) instanceof ZombieVillager zv) {
				en.setValue(zv.position());
			}
		}
	}
}
