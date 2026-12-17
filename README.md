# 纵横 Zongheng · 1.1.0

在 Minecraft 1.20.4 生存世界里一起修建双线铁路和冰船道。路线、用料和施工进度由服务端保存。内置 31 份服主投影，可以另外上传个人套装。

![实际游戏中的转弯铁路](docs/screenshots/zongheng-1.1-model.png)

## 安装

1. 客户端与服务端使用 Minecraft 1.20.4、Fabric Loader 0.20.1 或以上和匹配的 Fabric API。开发验证使用 0.97.3+1.20.4。模组目标为 Java 17。
2. 把 [zongheng-1.1.0.jar](build/libs/zongheng-1.1.0.jar) 复制到两端的 `mods/`。单机只需安装一次。`-sources.jar` 用于读源码。无需另外安装 Litematica，无需拷贝投影目录。
3. 可选装 Advanced Teleport 1.2.0。按 ATP 自身要求安装。纵横在验收通车后自动登记，未装 ATP 时保留全部规划与施工功能。
4. 先备份世界，在副本上校验服务器保护规则、材料账及实际试车效果。首次运行后检查服务端日志中“纵横已加载 31 件默认样板”。

## 从 1.0.0 升级

先停服备份整个存档。客户端和服务端都替换旧 JAR，两版不要共存。1.1.0 不清空旧漏斗，也不凭空把按钮变成命名牌。已经装好按钮的旧机器若要换装，请先停运矿车并人工取回按钮，核对首槽稳定的 1 张方向牌，再换入后四槽的同名占位牌。若还有施工中的旧工程，建议先在原版完成并结算后再升级。未装填的漏斗按新版重新核料，已交未使用的旧材料随结算退回。

## 从选线到通车

1. **J** 打开纵横，选择「工程 → 新工程」。铁路按两轨之间的中线作图，Y 填轨道所在层。冰道 Y 填冰面方块所在层。按 **O** 显隐附近的现场投影。
2. 点选起终点和途经点。右拖平移，滚轮缩放，左拖移动控制点。进入 3D 后左拖空白处旋转，拖黄色高度手柄抬升。选中直道点可设站。地形未知时先存草稿，沿线实地勘察后重新预览。
3. 在「检查」定位冲突、填写路口名并确认接岸建议。普通玩家在「管理」提交，权限等级 2 及以上的 OP 在「工程」审核。OP 自建可直接提交备料。改线批准后发起人须接受新版本。
4. 按投影手动清障，在「管理」按在线玩家名邀请贡献者，在「物资」分批提交普通物品。已有完全匹配的方块保留。仅批准的墩身和墩脚可直接进入水方块，其他障碍须手拆。发起人复核并开工，等待结构建成、装填完成。
5. 每个标准路口由玩家提供 276 张普通命名牌及机器材料。12 个识别漏斗各使用 2 张方向牌和 21 张名为“占位符”的牌，后四槽依次放 6、5、5、5 张。在「管理」以额外普通命名牌一换一制作行车牌。例如输入“南湖”，将“南湖左转”放进箱子矿车，从北口向南进车，检查是否从东口靠右出车并收回原牌。无匹配牌默认直行。
6. 确认通行、供电、回牌和站内发车后执行「试车验收」。服务器复核后转入通车并尝试同步 ATP。自定义机器的调试和载具试车由玩家负责。已通车线路在改线期间保持独立运营。新方案验收后接替旧线。改线申请取消或被拒时恢复原版，实际断路仍会触发巡检。停用和取消均保留已建方块。

详见[模板识别与校正](docs/templates.md)、[保护规则](docs/claims.md)、[按键与编辑器](docs/editor.md)、[桥隧和红石机器](docs/roads.md)、[ATP 对接和故障恢复](docs/atp.md)、[需求核对及验证范围](docs/progress.md)。

## 服主管理

首次运行生成 `config/zongheng.json`，停服后修改并重启生效。示例保护区覆盖主世界 X、Z 各 -16 至 16 的范围。默认保护区数组为空。

```json
{
	"uploadBytes": 2097152,
	"maxFiles": 64,
	"maxLength": 8192,
	"maxCells": 180000,
	"junctionAssist": true,
	"blocksPerTick": 48,
	"surveyPerTick": 2048,
	"maxProjects": 32,
	"maxPresets": 32,
	"protectedAreas": [
		{"dimension":"minecraft:overworld","x1":-16,"y1":-64,"z1":-16,"x2":16,"y2":319,"z2":16}
	]
}
```

| 参数 | 作用 |
| --- | --- |
| uploadBytes、maxFiles | 每套上传总字节数、文件数。另有限制解压 16 MiB、单边 512、体积 200 万、建筑 15 万格、128 件 |
| maxLength、maxCells | 控制点间曼哈顿距离之和、含净空的最大逐格方案 |
| junctionAssist | 默认 true，沿用 1.0 的标准路口道岔和回牌辅助。要由原机独立运行可设为 false，先在本服测试四个入口 |
| blocksPerTick、surveyPerTick | 轮转施工每刻处理数、勘察和巡检各自的每刻预算。低性能服务器可下调 |
| maxProjects、maxPresets | 每位发起人的工程与预设版本限额。请留意旧版文件的磁盘用量 |
| protectedAreas | 包含上下界的长方体列表。配合原版世界边界、出生点保护和玩家修改权限使用。可选接入 Common Protection API，未支持的领地模组请同步配置禁建区 |

每个存档的 `zongheng/` 保存 world.gz、版本方案、各工程的 .work 施工检查点和私有预设原件。请和玩家数据、区块及 ATP 存储一同备份、恢复。切勿在运行中替换其中一个文件。贡献按先交先用逐笔消耗，取消或结算后按原贡献人领取余额。发起人掉线时施工暂停。重启时等待发起人进入对应维度复核。若已记账位置或识别漏斗状态异常，先核对坐标、背包与机器，再手动恢复和复核。不要反复清空漏斗。

## 构建和复测

设 `JAVA_HOME` 指向 JDK 25，使用仓库 Gradle Wrapper。默认查找 `../ATP/build/libs/advanced_teleport-1.2.0.jar`，也可用 `-PatpJar=路径` 提供该编译依赖。缺失时只构建独立版。发行包不会内嵌 ATP。

```powershell
.\gradlew.bat test
.\gradlew.bat build
.\gradlew.bat runGametest
.\gradlew.bat -PwithAtp runGametest
.\gradlew.bat runClient
.\gradlew.bat runServer
```

仅开发环境可设置 `ZONGHENG_CLIENT_CHECK=true` 运行自动客户端流程，会新建独立测试世界并退出。严格模式使用 `-PstrictClient -PwithAtp runClient`。专服首次运行请自行核对 Minecraft EULA，`-PsmokeServer runServer --args="nogui"` 在 60 刻后正常关服。GameTest 和这些测试入口均从发行包排除。

工程沿用 [CC0-1.0](LICENSE)。投影原件位于 [litematic](litematic/)。
