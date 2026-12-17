package zongheng.modid.mixin;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import zongheng.modid.Receipt;

@Mixin(ServerPlayerEntity.class)
abstract class PlayerReceiptMixin implements Receipt {
	@Unique private String zongheng$transaction="";

	public String zongheng$getReceipt() { return zongheng$transaction; }
	public void zongheng$setReceipt(String id) { zongheng$transaction=id; }

	@Inject(method="readCustomDataFromNbt",at=@At("TAIL"))
	private void readReceipt(NbtCompound tag,CallbackInfo ci) {
		zongheng$transaction=tag.getString("zongheng:transaction");
	}

	@Inject(method="writeCustomDataToNbt",at=@At("TAIL"))
	private void writeReceipt(NbtCompound tag,CallbackInfo ci) {
		if (!zongheng$transaction.isEmpty()) tag.putString("zongheng:transaction",zongheng$transaction);
	}
}
