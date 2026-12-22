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
3. 方案传输使用每账号一个 ZIP 槽位，最多 32 MiB。用「上传方案」选择导出的 Rime ZIP，另一端点「下载方案」保存。上传会覆盖前一份。只导入来源可信的方案。Windows 端提供 ZIP 文件交换，未增加任意 Rime 方案的安装支持。
4. 在任一端生成独立的 32 字节随机密钥，离线备份，点「保存密钥」。另一端手动输入相同的 Base64 字符串并保存。不要把它用作登录密码，也不要通过云剪贴板传送。Android 通过 Keystore、Windows 通过当前用户 DPAPI 保护本机保存的凭据和密钥，重启后保留。退出、卸载或清除数据前先备份，服务端无法找回。
5. 点「发送文本」发送当前系统剪贴板，另一端点「接收文本」。Android 接收到伏羲历史并将列表首条写入系统，有置顶时优先置顶项。Windows 写入系统剪贴板。一次最多 64 KiB UTF-8，只保留最近一次发送的密文。接收可能替换当前系统剪贴板，系统或本机历史仍可能保留明文。避免发送密码等敏感信息。更换密钥后两端都要重新配置并发送新文本。

服务器能读取词库和方案，能看到剪贴板密文长度及访问时间。剪贴板数据采用 AES-256-GCM，依次存放随机 12 字节 IV、密文和 16 字节认证标签。服务端没有解密密钥。密文认证可检测内容损坏，不能阻止服务器回放旧密文。数据库位于 `/var/lib/fuxi/cloud.sqlite`，请限制访问并妥善保护备份。

用 `python3 -B server/test_sync.py` 在临时数据库运行协议测试。
