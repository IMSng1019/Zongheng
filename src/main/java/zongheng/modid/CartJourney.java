package zongheng.modid;

import net.minecraft.nbt.NbtCompound;

/** The cart and the pending turn share one entity save. */
public interface CartJourney {
	NbtCompound zongheng$getTrip();
	void zongheng$setTrip(NbtCompound trip);
}
