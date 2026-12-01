wemining-overlay / libs — 本地编译依赖（compileOnly）
=========================================================

masa 系（malilib / litematica）没有可用的公共 maven（masa.dy.fi 不可达），
modmenu 也不需要远程坐标，因此这三个 jar 直接以
`compileOnly files("libs/xxx.jar")` 的形式参与编译（见 build.gradle）。
它们 **不会** 被打进本模组的 jar，运行时由玩家 mods 目录提供。

来源实例
--------
D:\Minecraft\PCL\.minecraft\versions\26.2-Fabric 0.20.1\mods\

文件清单
--------
1) malilib-fabric-26.2-0.29.3.jar
   原路径: 26.2-Fabric 0.20.1\mods\malilib-fabric-26.2-0.29.3.jar
   大小  : 1,959,220 bytes
   SHA1  : c5a86e2c868d8918265361694eebbb73eee6c861

2) litematica-fabric-26.2-0.28.4.jar
   原路径: 26.2-Fabric 0.20.1\mods\litematica-fabric-26.2-0.28.4.jar
   大小  : 1,873,068 bytes
   SHA1  : a7f32029d38325b451d27072997f14aa2c3d3286

3) modmenu-20.0.1.jar
   原路径: 26.2-Fabric 0.20.1\mods\modmenu-20.0.1.jar
           （mods 下同时存在带中文原名前缀的 "[模组菜单] modmenu-20.0.1.jar"，
             两者内容一致，这里取无前缀的那个，保证依赖坐标式的文件名稳定）
   大小  : 614,002 bytes
   SHA1  : 8562dee49eae1a6bdd14b026be1b300aedb5ce0f

运行环境版本对齐（供 D 阶段核对）
-------------------------------
Minecraft      26.2（未混淆，mojmap 类名）
Fabric Loader  0.20.1
fabric-api     0.161.0+26.2
JDK            25（D:\jdk25，javac 25.0.1）

注意
----
- 这三个 jar 只用于编译期类型检查；签名一律用
  `D:\jdk25\bin\javap.exe -cp libs/<jar> -p <类名>` 实测核对，禁止凭记忆改动。
- 更换 jar 版本时必须同步更新 build.gradle 的 files(...) 路径与本文件。
