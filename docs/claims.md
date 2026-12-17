# 领地保护与施工授权

## 服主设置

纵横在服务端逐格检查可否放置方块，兼容 [Common Protection API](https://github.com/Patbox/common-protection-api)（CPA）。目标组合为 Minecraft 1.20.4 Fabric 和 `eu.pb4:common-protection-api:1.0.0`。纵横不内嵌该库。安装支持 CPA 的领地模组及其要求的依赖即可。若领地模组已经内嵌这个库，无需重复安装。

服主还需确认所用领地模组会向 CPA 注册实际保护规则。**只安装 API 本身不会创建领地，也不会自动接管其他插件的权限。** 若插件未接入 CPA，可安装专门的对接模组，或使用纵横配置中的 `protectedAreas` 明确禁止施工。

首次触发权限判断时，若日志显示「纵横已接入 Common Protection API 的方块放置检查」，表明方法已解析成功。该日志无法证明具体领地规则生效，正式启用前可按以下流程验收。

1. 用普通玩家在无建造权限的领地内画一段道路，确认检查结果标出权限冲突，无法开工。
2. 授予权限，再检查同一位置。确认其他审批、材料与清障要求仍然有效。
3. 开工后撤回权限，检查下一批施工是否暂停，受保护位置是否保持原样。恢复权限后复核续建。
4. 用跨越领地边界的路线重复检查，尤其注意同一区块内相邻的授权与未授权位置。OP 可能拥有领地插件自己的绕过权限，测试时应包含普通玩家。

## 检查方式和失败处理

纵横通过 Fabric 模组 ID `common-protection-api` 检测可选依赖，调用 `eu.pb4.common.protection.api.CommonProtection.canPlaceBlock(World, BlockPos, GameProfile, PlayerEntity)`。参数取自当前服务端世界与实际接受检查的玩家。各保护方都同意时才通过该项，原版权限、世界边界、纵横配置和工程占地限制继续独立生效。

方法签名与所有提供者的判定顺序已核对[发布版 1.0.0 源码包](https://maven.nucleoid.xyz/eu/pb4/common-protection-api/1.0.0/common-protection-api-1.0.0-sources.jar)及本工程 Yarn 1.20.4+build.3 映射。服务端缓存方法句柄，不缓存玩家或区块的允许结果。每格读取当下权限。若 CPA 未安装，跳过该项。已安装但无法绑定时拒绝施工，修复依赖后重启。调用期间如适配器抛出异常，服务端记录位置和原因，暂时拒绝该适配器负责的所有授权，5 秒后下一次查询时重试。

## 扩展其他领地模组

服务端对接模组可在公共初始化时调用 `zongheng.modid.server.Claims.register`，传入独有的 `Identifier` 和 `Claims.Rule`。以下示例拒绝主世界以外的工程，演示如何叠加自己的规则。

```java
AutoCloseable registration = Claims.register(
	new Identifier("example", "overworld_only"),
	(world, player, pos) -> world.getRegistryKey().equals(World.OVERWORLD)
);
```

实现 `mayBuild(ServerWorld world, ServerPlayerEntity player, BlockPos pos)` 时应查询领地插件的方块放置权限。回调运行于服务器线程，应快速返回且避免同步网络或磁盘访问。每个 ID 同时只能注册一次。返回的句柄可调用 `close()` 注销，仅影响本次注册。

**验证边界**　本说明基于已核对的 API 签名。尚未在实际领地模组、服主权限组合或混合插件服下完成上述流程。其他 CPA 版本仅在模组 ID 和方法签名一致时可能兼容，未列为已验证环境。
