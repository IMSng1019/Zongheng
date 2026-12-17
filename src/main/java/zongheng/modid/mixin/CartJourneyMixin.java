package zongheng.modid.mixin;

import net.minecraft.entity.vehicle.StorageMinecartEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import zongheng.modid.CartJourney;

@Mixin(StorageMinecartEntity.class)
abstract class CartJourneyMixin implements CartJourney {
	@Unique private NbtCompound zongheng$trip;

	public NbtCompound zongheng$getTrip() { return zongheng$trip; }
	public void zongheng$setTrip(NbtCompound trip) { zongheng$trip=trip; }

	@Inject(method="readCustomDataFromNbt",at=@At("TAIL"))
	private void readJourney(NbtCompound tag,CallbackInfo ci) {
		zongheng$trip=tag.contains("zongheng:trip") ? tag.getCompound("zongheng:trip").copy() : null;
	}

	@Inject(method="writeCustomDataToNbt",at=@At("TAIL"))
	private void writeJourney(NbtCompound tag,CallbackInfo ci) {
		if (zongheng$trip!=null) tag.put("zongheng:trip",zongheng$trip.copy());
	}
}
