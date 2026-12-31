# 从暂存仓库验证模组接入

这是一个独立的 NeoForge 26.3 测试工程。`work.nekow` 只从指定目录解析，不引用 PD 工程的类目录，不回退到 Maven Central。版本取自仓库根目录的 `gradle.properties` 和 26.3 的 `target.properties`。使用 JDK 25，在仓库根目录运行。

## 构建与检查

如果已有本轮 CI 的 Maven 暂存目录，直接将 `$repo` 指向该目录，跳过发布到本地的步骤。

```powershell
$repo = Join-Path $PWD 'build/consumer-staging'
$init = (Resolve-Path .github/scripts/maven-staging.init.gradle).Path
foreach ($mc in '26.3', '1.20.4') {
    python -B tools/recording/gradle_job.py -- -p "platforms/neoforge-$mc" -I $init "-PpdCiMavenRepository=$repo" publishMavenPublicationToCiStagingRepository
    if ($LASTEXITCODE) { throw "暂存 $mc 失败" }
}
python -B tools/recording/gradle_job.py -- -p tools/consumer-test "-PpdCiMavenRepository=$repo" check verifyKff
```

`check` 只需 26.3 制品。它从公开教程中提取完整的 Java 和 Kotlin 代码块，只添加宿主包名。示例缺失、重名或编译失败会中止构建。普通宿主不内嵌 PD；Jar-in-Jar 宿主的嵌套依赖、编译和运行时解析到的主包都必须与暂存包逐字节相同。`verifyKff` 另从 1.20.4 的 Maven 坐标解析 `:kff`，检查分类包、标准库排除和 Kotlin for Forge 依赖。它不启动旧版游戏。

## 在专服执行示例

`check` 不启动游戏。将 `$eula` 指向你已接受许可的测试服的 `eula.txt`；任务只读取并复制该文件，不修改原测试服。运行目录位于本工程的 `build/server/<模式>`，测试服仅监听回环地址。

```powershell
$eula = (Resolve-Path 'run/neoforge-26.3/server/eula.txt').Path
foreach ($mode in 'standalone', 'embedded', 'pair') {
    python -B tools/recording/gradle_job.py -- -p tools/consumer-test "-PpdCiMavenRepository=$repo" runServer "-PpdConsumerMode=$mode" "-PpdConsumerEula=$eula"
    if ($LASTEXITCODE) { throw "消费者测试失败：$mode" }
}
```

Linux 上将 `python -B tools/recording/gradle_job.py --` 换成 `bash ./gradlew --no-daemon`，所有路径参数使用绝对路径。

NeoForge 的开发源集只加载空启动器。测试服从 `mods/` 加载打包后的宿主，验证 PD 的父制品、`/pdraw` 的可用性、Java 和 Kotlin 圆环创建与回收，以及 Java 配方爆发和移除。`pair` 让两个独立模组各自内嵌同一版本的 PD，只传递组 UUID，验证另一宿主能取到同一个组并移除。每次运行先重置结果，只有宿主写入本次对应的通过标记且服务端正常退出，Gradle 才会打印 `[PD-CONSUMER] PASS <模式>`。这些检查不验证客户端画面或联机同步。
