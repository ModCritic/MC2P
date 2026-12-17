package mc2p.mixin;

import java.util.UUID;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a parsed selector can reach, for the command checks (see ClaudeCommands). */
@Mixin(EntitySelector.class)
public interface EntitySelectorAccessor {
	@Accessor("playerName")
	String mc2p$playerName();

	@Accessor("entityUUID")
	UUID mc2p$entityUUID();

	@Accessor("type")
	EntityTypeTest<Entity, ?> mc2p$type();
}
