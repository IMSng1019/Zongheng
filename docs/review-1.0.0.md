# 纵横 1.0.0 补充复核

2026-12-17，针对本地提交 `ba0d2ba` 和工作树中的[需求](../prompt.txt)、[设计](plans/2026-12-17-zongheng-design.md)。上次把多个局部场景通过概括成了整章完成，现予更正。以下问题均未修复。

## 独立游戏测试世界实测

Fabric GameTest，Minecraft 1.20.4，装有 ATP 1.2.0。使用真实箱子矿车及漏斗，审批场景使用测试角色及预置背包。三项测试均未通过，其中矿车测试含多种工况。

| 需求 | 复现与观察 | 影响和代码入口 |
| --- | --- | --- |
| 五 3、5 | 内置路口旋转 180°，12 个识别漏斗稳定后，北口发车。车内有「南湖左转」1 张、石头按钮 20 个、钻石 4 颗。车从东口驶出时有 2 张牌、19 个按钮、4 颗钻石。右转识别漏斗只剩 0 张牌和 22 个按钮。同旋转、同方向、无按钮的对照车保持 1 张牌和 4 颗钻石 | 货物串入机器，漏斗未复位。车和漏斗的牌数变化方向相反，没有证据说明凭空复制。[JunctionControl.java 108–133](../src/main/java/zongheng/modid/server/JunctionControl.java#L108) 只核对命名牌 |
| 五 5、九 | 同一座旋转 90° 的路口，北口左转车与东口右转车同时发出。东口车正常驶出，北口车到第 105 刻仍在相对位置 (0,0,-2)。测试到此结束，未判断是否永久卡住 | [JunctionControl.java 62–89](../src/main/java/zongheng/modid/server/JunctionControl.java#L62) 只锁定一辆车的道岔，另一辆没有停车等待机制 |
| 五 5、6 | 在独立测试副本关闭辅助。北口左转车实际向西驶出，北口右转车出站时 0 张牌。此前 88 车测试启用了辅助 | [JunctionControl.java 108–166](../src/main/java/zongheng/modid/server/JunctionControl.java#L108) 在车与漏斗之间移牌并直接控制道岔。原件中参考木桶为空，原机独立分流和回牌未达标 |
| 二 2、三 3、八 2 | 上传一座两端接口正确、中间双轨同一排各缺一格的 9 格 NBT 车站，配合原件直道。普通角色提交、OP 批准、交料、自动施工、发起人确认验收。现场核对缺口两边有轨且中央两格为空。规划问题列表为空，工程进入 OPEN，ATP 登记 4 段、0 站 | [Piece.java](../src/main/java/zongheng/modid/plan/Piece.java#L137) 主要检查接口。[Works.java](../src/main/java/zongheng/modid/server/Works.java#L396) 复核逐格匹配和漏斗后直接通车。ATP 正确拆开断点，但纵横错误地宣告全线通车 |
| 六 3、八 4 | 预先建好已登记的 5 格冰道，发起人只将终点延长 3 格并保存草稿。尚未送审，原冰面仍在，原来 1 条 ATP 记录已撤回，项目只剩 DRAFT | [Works.java](../src/main/java/zongheng/modid/server/Works.java#L370) 直接替换运营工程。[AtpProvider.java](../src/main/java/zongheng/modid/server/AtpProvider.java#L55) 将非通车版本视为无需登记。运营版本和改线申请应分开保存 |

## 补充单元测试

六项均已运行并复现问题。测试调用生产逻辑，地形和损坏标记由测试提供。

| 需求 | 实际结果 | 代码位置 |
| --- | --- | --- |
| 一 1 | 请求输入 Y=4160，经网络序列化和解码变为 64，超限信息在服务端检查前丢失。未在世界中施工 | [Wire.java 27–29](../src/main/java/zongheng/modid/Wire.java#L27) |
| 四 3 | 默认坡道从 (10,64,0) 至 (30,69,0) 单独规划通过。前接 (0,64,0) 的平道后误报还差 1 格 | [RoutePlanner.java](../src/main/java/zongheng/modid/plan/RoutePlanner.java#L155)、[Span.java](../src/main/java/zongheng/modid/plan/Span.java#L240) |
| 四 7、8 | 「直线 桥1」海床 Y=40，仅一格突起到 45。规划将 45 格墩脚底面统一放在 46，44 格下方仍有空隙，只记录一个墩脚支撑点，无阻断提示 | [Bridge.java 77–96](../src/main/java/zongheng/modid/plan/Bridge.java#L77) |
| 三 3、八 2 | 上述缺轨 NBT 车站通过解析与规划，几何计算得到 4 段和 0 站 | [Analysis.java 54–98](../src/main/java/zongheng/modid/template/Analysis.java#L54) |
| 三 6、七 2 | 导入两面附着的发光地衣，材料核算只收 1 个。尚未进行游戏内采收测试 | [Material.java 36–43](../src/main/java/zongheng/modid/template/Material.java#L36) |
| 八 3、4 | 将默认车站的 66 个非轨道机器方块标记故障，保留轨道。生成的 ATP 数据仍包含该站。仅验证几何转换，未实测此时的传送行为 | [RoadGeometry.java 193–215](../src/main/java/zongheng/modid/server/RoadGeometry.java#L193) |

## 代码审查发现及验收缺口

下列各项尚未在本轮逐项实测。

* **一、六、七**　[Editor.java](../src/client/java/zongheng/modid/client/Editor.java#L657) 在待接受、已批准、暂停等状态可发送重新规划请求。[Works.java](../src/main/java/zongheng/modid/server/Works.java#L301) 生成没有原账本的临时项目。客户端覆盖预览，可能出现已交量归零、改线对照丢失或挖空后隧道投影消失。实际施工仍用冻结版本。查看获批方案宜用管理页的「复核清障与用料」。旧版对照只画控制线并显示占地增减总数。[现场投影](../src/client/java/zongheng/modid/client/Blueprint.java#L155) 使用透明盒，无法检查坡轨和机器朝向。
* **二、三、四**　[Templates.java](../src/main/java/zongheng/modid/template/Templates.java#L76) 将局部禁切扩大为整件。重复周期可修改，但[短补逻辑](../src/main/java/zongheng/modid/plan/Span.java#L158) 仍按整件长度和头部截面铺设，未验证截断后的供电、灯柱和护栏连续性。冰道一律拒绝高差，没有验证自定义升降段的流程。自动拆分依赖空平面。水和水草共存时[环境剔除](../src/main/java/zongheng/modid/template/BlueprintReader.java#L141) 可能连同石质轨基一起删掉。
* **三、六**　[Works.java](../src/main/java/zongheng/modid/server/Works.java#L339) 中 OP 改线和预览按工程作者身份取套装。服务端还应限制可审查的私有版本范围。未验证已知其他私有版本 ID 时的越权预览。
* **四**　[Site.java](../src/main/java/zongheng/modid/server/Site.java#L114) 采集高度图，[Span.java](../src/main/java/zongheng/modid/plan/Span.java#L33) 主要按中心列判断穿山。悬空高架与山体可能混淆，单侧入山可能漏判。桥端向外只搜同向 128 格和同高岸面。
* **七**　[Construction.java](../src/main/java/zongheng/modid/server/Construction.java#L154) 整批预扣并保存，再逐格写世界。中间失败时，已记账但未落地的材料需人工核对。取消只退未计为消耗的部分。未模拟强杀或断电。每批都同步压缩并刷盘整个世界账本，[交料和退款](../src/main/java/zongheng/modid/server/InventoryOps.java#L23) 还触发全服玩家数据保存。每刻方块数上限无法控制这些操作的耗时。
* **八**　[AtpProvider.java](../src/main/java/zongheng/modid/server/AtpProvider.java#L73) 先注销再提交新批次，后续注册失败时不能整体回滚。巡检没有根据每座路口完整的红石运行情况判断转向连接。
* **九**　仍缺真人多人从上传到重启、试车、严格传送的整套验收，另缺车辆过路口时卸载区块、同车跨多路口、实际驾驶冰船、不同 GUI 缩放、长线压力、发行 JAR 在独立整合环境的安装验证。之前的正常关服恢复、严格模式往返等通过记录仍有效，范围见[原台账](progress.md)。

## 复测与文件

本轮临时诊断位于 `build/review/`，未加入默认构建，清理 build 时会删除。使用 JDK 25 和本机 ATP 1.2.0。在工程根目录执行。

```powershell
.\gradlew.bat test --offline -I build/review/inspect.gradle --tests zongheng.modid.server.ExtraReviewTest
.\gradlew.bat runGametest --offline -PwithAtp -I build/review/real.gradle --no-configuration-cache
.\gradlew.bat test gametestClasses --offline
```

前两条用于暴露上述问题，均返回失败。最后一条恢复常规测试配置，原有 25 项 JUnit 全部通过，只编译了常规 GameTest。本轮未重跑全部原版游戏测试。可查看本地 [JUnit 报告](../build/review/report/index.html)、[GameTest 结果](../build/review/real-results.xml) 和 [含矿车计数的服务端日志](../build/review/server/logs/latest.log)。发行包 SHA-256 仍为 `DD22B91AA42BEAAFC19E7268D03F4BFBFD0D886FEA5B7827CBBE37A2A23CDCBB`。
