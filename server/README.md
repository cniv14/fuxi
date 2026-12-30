# 伏羲私有云

Ubuntu 24.04 上用 Gunicorn、Nginx 和 SQLite 运行。准备一个指向本机的域名及受信任的 TLS 证书，仅向外开放 HTTPS。默认配置使用已有的 Let's Encrypt 证书，部署前把示例域名和证书路径换成自己的。

在仓库根目录执行以下命令。首次部署建立独立系统用户，升级时跳过已完成的用户创建和账号初始化。

```bash
sudo apt update
sudo apt install nginx gunicorn python3
sudo useradd --system --home-dir /var/lib/fuxi --shell /usr/sbin/nologin fuxi
sudo install -d -m 755 /opt/fuxi
sudo install -d -m 700 -o fuxi -g fuxi /var/lib/fuxi
sudo install -m 644 server/sync.py /opt/fuxi/
sudo install -m 644 server/fuxi.service /etc/systemd/system/
sudo -u fuxi python3 /opt/fuxi/sync.py myuser
sudo systemctl daemon-reload
sudo systemctl enable --now fuxi.service
sudo install -m 644 server/nginx.conf /etc/nginx/conf.d/fuxi.conf
sudoedit /etc/nginx/conf.d/fuxi.conf
sudo nginx -t && sudo systemctl reload nginx
curl --fail --user myuser https://sync.example.com/v1/account
```

最后一条也要使用实际域名。出现密码提示时输入登录密码，成功会返回 HTTP 200 和空响应体。用 `sudo systemctl status fuxi` 检查服务。更新代码后执行 `sudo systemctl restart fuxi`。账号只在服务器本机创建，再次运行同名账号命令可重置登录密码并保留数据。用户名限 1 至 64 个英文字母、数字、点、下划线和短横线。使用独立的强密码，至少 12 字节。登录使用 HTTPS Basic，服务端仅存储加盐 scrypt 密码摘要。不要直接对外暴露 8787 端口，也不要记录 Authorization 请求头或请求正文。

## 使用自定义 HTTPS 端口

客户端的「私有云同步」填写服务器根地址，例如 `https://sync.example.com:8788` 或 `https://192.0.2.41:8788`。示例地址需替换成真实域名或完整 IP，不要填写星号、账号、路径或 `/v1/account`。如果使用域名证书，请使用证书对应的域名。直接使用 IP 时，受信任证书的 SAN 必须包含该 IP 的 iPAddress 项。

示例 Nginx 默认监听 443。要使用 8788，在同一 server 块内把 `listen 443 ssl;` 改为 `listen 8788 ssl;`。如果需要同时支持两个端口，就保留原行并增加一行。将 `server_name` 和证书路径改为部署的实际值。运行 `sudo nginx -t && sudo systemctl reload nginx` 并确保系统防火墙和云安全组允许客户端访问 TCP 8788。后端仍仅监听 127.0.0.1:8787。

在能访问该服务器的设备上测试，以下命令不发送密码。

```bash
curl -i https://sync.example.com:8788/v1/account
```

- 返回 401 表示已到达需要登录的接口。登录时仍报 401 请检查账号密码。
- 返回 404 请检查反向代理是否保留完整的 `/v1/` 路径，502 请检查 fuxi 服务。
- 拒绝连接或超时请检查 HTTPS 监听、防火墙和安全组。
- 证书错误请核对证书有效期、完整信任链和访问地址。不要跳过证书验证。

## 双端使用

1. Android 打开「首页 → 私有云同步」，Windows 打开「配置中心 → 双端同步」。输入相同的 HTTPS 根地址、账号和密码并登录。
2. 在一端点「合并云端词库」，再到另一端合并。支持全拼、五笔 86 和英语的个人词条、词频与偏好。重复合并不会重复计数。如提示其他设备已更新，请再合并一次。不同账号仍会使用同一台机器上的本地词库，只连接本人的账号。
3. 方案传输使用每账号一个 ZIP 槽位，最多 32 MiB。用「上传方案」选择导出的 Rime ZIP，另一端点「下载方案」保存。上传会覆盖前一份。两端上传前和下载写入前都校验 ZIP 目录、条目名称、长度与 CRC。支持单卷普通 ZIP、UTF-8 路径、存储或 Deflate 压缩，最多 1500 项、解压后合计最多 192 MiB，拒绝加密、重复路径、空内容和损坏的包。Windows 使用同目录临时文件替换。Android 校验通过才打开文档输出流，写入中断时能否恢复由文档提供方决定。校验不会检查方案逻辑，只导入来源可信的方案。Windows 端提供 ZIP 文件交换，未增加任意 Rime 方案的安装支持。
4. 在任一端生成独立的 32 字节随机密钥，离线备份，点「保存密钥」。另一端手动输入相同的 Base64 字符串并保存。不要把它用作登录密码，也不要通过云剪贴板传送。Android 通过 Keystore、Windows 通过当前用户 DPAPI 保护本机保存的凭据和密钥，重启后保留。退出、卸载或清除数据前先备份，服务端无法找回。
5. 点「发送文本」发送当前系统剪贴板，另一端点「接收文本」。Android 接收到伏羲历史并将列表首条写入系统，有置顶时优先置顶项。Windows 写入系统剪贴板。一次最多 64 KiB UTF-8，只保留最近一次发送的密文。接收可能替换当前系统剪贴板，系统或本机历史仍可能保留明文。避免发送密码等敏感信息。更换密钥后两端都要重新配置并发送新文本。

服务器能读取词库和方案，能看到剪贴板密文长度及访问时间。剪贴板数据采用 AES-256-GCM，依次存放随机 12 字节 IV、密文和 16 字节认证标签。服务端没有解密密钥。密文认证可检测内容损坏，不能阻止服务器回放旧密文。数据库位于 `/var/lib/fuxi/cloud.sqlite`，请限制访问并妥善保护备份。

用 `python3 -B server/test_sync.py` 在临时数据库运行协议测试。

## 升级到 alpha.20 的增量同步

在新版仓库根目录执行，原有账号和数据库继续使用。先备份数据库，先升级服务端再升级客户端。旧版客户端仍可使用原接口。

```bash
sudo install -m 644 server/sync.py /opt/fuxi/sync.py
sudo systemctl restart fuxi
sudo systemctl is-active fuxi
```

反向代理需转发 `/v1/delta` 与双向 `X-Revision` 请求和响应头。首次或无法匹配基线时下载完整词库，之后按版本拉取变动。两端按设备合并计数并只上传差异行，含词频、优先级和忘记记录。服务端核对版本与合并后的校验值，冲突时客户端最多尝试三次。无变化不上传词库。服务端保留最近 256 个版本的索引和每个词的最新状态。

在两端分别开启自动同步。Android 输入法服务收到复制、剪切或普通键盘开关事件时检查更新，学习上屏后也会检查。Windows 配置中心运行时检查前台和输入焦点变化及剪贴板更新，可最小化。使用中约每 10 秒检查远端，连续触发会合并。系统限制后台运行、断网或服务停止时不能保证即时送达。

剪贴板自动同步需另行开启，使用独立密钥，按版本校验并比较内容，仅发送最新一条文本。未标为敏感的复制内容也可能包含秘密，处理敏感数据前请关闭。方案 ZIP 仍手动交换。日志和选择样本不走私有云接口。

## alpha.23 设备来源与整包配置

按上方升级命令替换 sync.py 并重启服务。代理需转发 /v1/config 并保留双向 X-Fuxi-Clip 头。两个客户端继续使用原来的剪贴板正文格式，设备名与时间以单独 AES-GCM 密文绑定到正文密文的 SHA-256，密钥仍只保存在客户端。旧客户端没有来源时显示接收时间和「其他设备」。旧服务不会保存来源信息。

安卓私有云中的「上传整包配置」和「下载并恢复」使用独立配置密码、伏羲分块加密备份格式及每账号一个 /v1/config 槽位，最大 32 MiB。整包需主动操作，最后一次上传覆盖上一次；与自动同步词频、剪贴板和单份 Rime ZIP 分开。忘记配置密码无法恢复云端配置。大包请使用本地 ZIP。

方案上传在 SQLite 写事务之前校验完整 ZIP，失败返回 HTTP 400，原数据和修订号保持不变。支持单卷普通 ZIP、UTF-8 路径、存储与 Deflate 压缩，最多 1500 项、解压总量 192 MiB。拒绝加密、ZIP64、空包、路径越界、同名项、目录与本地头不符、长度或 CRC 错误。服务端只在内存中按块校验，不提取文件到磁盘，不执行方案。通过校验不代表方案可信或一定能部署。


### 方案 ZIP 回归检查

在仓库根目录执行 `python3 -B tools/fuxi/check_scheme_zip.py` 检查服务端。配置 JDK 17 的 `JAVA_HOME`、Gradle 9.6.1 的 `GRADLE_HOME` 和 Mono 的 `mcs`、`mono` 后，运行 `bash tools/fuxi/check_scheme_zip.sh`。同一组样例会经过服务端校验、Android 文件输出回调和 Windows 临时文件替换，检查成功时字节一致、拒绝时旧文件不变。

### 云端配置写入保护

服务端在替换配置前检查 Android FUXIBK01 的分块长度、数量、结束块和文件末尾。空包、截断、超限或附加尾部数据返回 HTTP 400，原配置和版本号保持不变。更新服务端并重启服务后生效，无需迁移数据库。服务端不解密，无法识别长度不变的密文损坏，恢复时仍由客户端验证。
