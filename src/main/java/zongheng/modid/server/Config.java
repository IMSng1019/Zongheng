package zongheng.modid.server;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Wire;
import java.nio.file.*;
import java.util.List;
import java.io.*;

final class Config {
	int uploadBytes=2097152, maxFiles=64, maxLength=8192, maxCells=180000;
	boolean junctionAssist=true;
	int blocksPerTick=48, surveyPerTick=2048, maxProjects=32, maxPresets=32;
	List<Box> protectedAreas=List.of();
	record Box(String dimension,int x1,int y1,int z1,int x2,int y2,int z2) {
		boolean contains(String world,BlockPos p) {
			return dimension.equals(world) && p.getX()>=x1 && p.getX()<=x2 && p.getY()>=y1 && p.getY()<=y2 && p.getZ()>=z1 && p.getZ()<=z2;
		}
	}

	static Config load() throws IOException {
		Path file=FabricLoader.getInstance().getConfigDir().resolve("zongheng.json");
		if (!Files.exists(file)) Files.writeString(file,Wire.JSON.newBuilder().setPrettyPrinting().create().toJson(new Config()));
		Config c=Wire.JSON.fromJson(Files.readString(file),Config.class);
		if (c.uploadBytes<1 || c.uploadBytes>3145728 || c.maxFiles<1 || c.maxFiles>128 || c.blocksPerTick<1 || c.blocksPerTick>1024
				|| c.maxLength<1 || c.maxLength>32000 || c.maxCells<1 || c.maxCells>400000 || c.surveyPerTick<1 || c.surveyPerTick>65536
				|| c.protectedAreas==null) throw new IOException("config/zongheng.json 参数超限");
		return c;
	}
}
