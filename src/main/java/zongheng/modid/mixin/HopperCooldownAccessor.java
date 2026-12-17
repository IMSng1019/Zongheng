package zongheng.modid.mixin;

import net.minecraft.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Used only by the standard junction's assisted return chute. */
@Mixin(HopperBlockEntity.class)
public interface HopperCooldownAccessor {
	@Accessor("transferCooldown")
	int zongheng$getCooldown();

	@Accessor("transferCooldown")
	void zongheng$setCooldown(int ticks);
}
