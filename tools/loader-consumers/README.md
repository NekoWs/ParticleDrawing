# Fabric 与 Forge 成品消费测试

两个独立 Java 工程不包含 PD 工程，也不编译 PD 源码。用 JDK 25 启动仓库的 Gradle Wrapper，Forge 还需要 Java 17 工具链和旧构建工具所需的 JDK 8。以下命令从仓库根目录执行。

## 编译、内嵌和验包

先准备与根 `gradle.properties` 的 `mod_version` 相同的成品。已有成品可跳过这一步。

```powershell
python -B tools/recording/gradle_job.py -- -p platforms/fabric -PminecraftVersion=26.3 build
python -B tools/recording/gradle_job.py -- -p platforms/forge -PminecraftVersion=1.20.1 build
```

```powershell
python -B tools/recording/gradle_job.py -- -p tools/loader-consumers/fabric clean verifyConsumer
python -B tools/recording/gradle_job.py -- -p tools/loader-consumers/forge clean verifyConsumer
```

默认读取 `platforms/<loader>/build/<mc>/libs`。可给消费工程传 `"-PpdLibs=<绝对目录>"` 指向保留原文件名的成品目录。不会选取其他版本或从远程补取 PD。

* Fabric 26.3：Loom `implementation` 和 `include` 使用同一主包。只给本地 JAR 配置 Ivy 模块标识，避免 `include` 无法识别无坐标的文件依赖。
* Forge 1.20.1：用 `-unobfuscated.jar` 编译，JarJar 只放无分类后缀的 SRG 主包。Forge Renamer 重映射宿主，检查的是 `renameJar` 而不是开发 JAR。检查宿主所有探针中的 Minecraft 方法和字段链接，以及 PD 内部同一调用在开发包与正式包的命名差异。
* 两边的 `check` 都包含 `verifyConsumer`。校验实际编译依赖、宿主入口、内嵌声明及唯一嵌套 JAR 与主包逐字节一致，再按宿主字节码中每个 PD 调用的类、方法、描述符和静态属性检查正式包。成功日志为 `[PD-CONSUMER] Verified ...`。这一步不启动游戏。

## 可选：正式专服验证

从相应工程 `build/pdconsumer/libs/` 取无分类后缀的宿主 JAR，放进对应加载器的干净测试服 `mods`。Fabric 还需对应 Fabric API。不要放入独立 PD、开发 JAR 或 KFF。正常启动测试服，确认日志有 `[PD-CONSUMER] PASS pdconsumer`。探针检查库模式未注册 `/pdraw`，通过公开 API 创建 32 颗粒子的圆环并移除。测试服不会自动退出。

测双宿主时，另构建同一加载器的第二个模组：

```powershell
python -B tools/recording/gradle_job.py -- -p tools/loader-consumers/fabric -PpdPeer clean verifyConsumer
python -B tools/recording/gradle_job.py -- -p tools/loader-consumers/forge -PpdPeer clean verifyConsumer
```

从 `build/pdpeer/libs/` 取第二个无分类后缀的宿主 JAR，与第一个一起安装。用 JVM 参数 `-Dpd.consumer.pair=true` **重新启动正式测试服**。两个模组的 ID、包名不同；先运行者只传出粒子组 UUID，后运行者必须通过自己的 `ParticleManager` 找到并删除该组。日志应先有 `[PD-CONSUMER] READY`，再有另一个宿主的 `[PD-CONSUMER] PASS pair`；仅有 READY 不算通过。
