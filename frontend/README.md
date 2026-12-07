# 黑马点评前端

这是从本地 Nginx 站点提取的静态前端，包含首页、登录、店铺、探店笔记、AI 助手和结算确认页。页面使用项目原有的 Vue 2、Element UI 和 Axios 文件。

## 文件结构

- `public/` 存放页面、CSS、JavaScript、图标和版本库里的示例图片。
- `nginx.conf` 提供静态站点配置，并把 `/api/` 请求转发到本地 Java 服务。

## 本地运行

1. 按[主项目说明](../README.md#本地启动)启动 Java 后端，AI 助手功能还需要启动 Python 服务。
2. 将 `public/` 中的内容复制到 Nginx 安装目录下的 `html/hmdp/` 中，使首页位于 `html/hmdp/index.html`。
3. 将本目录的 `nginx.conf` 用作 Nginx 安装目录的 `conf/nginx.conf`。已有自定义配置时，可将本示例中的站点配置合入现有配置。
4. 启动 Nginx 后打开 [黑马点评首页](http://localhost:8080/)。Java 端口发生变化时，相应修改 `nginx.conf` 中的代理地址。

页面通过同源的 `/api/` 调 Java，Java 再转发 AI 助手请求给 Python。DeepSeek API Key 和内部口令在后端启动时配置。
