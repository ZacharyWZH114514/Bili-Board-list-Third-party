# biliboard 代理（Cloudflare Worker）

App 的「数据源镜像」配套脚本。用来绕过 biliboard.uk 的 Cloudflare 人机验证。

## 为什么需要

站点 2026-12 前后开了 Cloudflare 托管挑战（Turnstile）。普通 HTTP 请求拿到的是
403 + `Just a moment...`；Android WebView 里虽然会自动跑验证脚本，但在后台/不可见的
WebView 里经常会超时。Worker 跑在 Cloudflare 边缘，请求从 CF 网络内部发起，不会被挑战，
所以是最稳的一条路。

## 部署

1. 登录 https://dash.cloudflare.com/ → **Workers & Pages** → **Create** → **Worker**
2. 把 `worker.js` 全文粘进去 → **Deploy**
3. 复制分配到的地址：`https://biliboard-proxy.xxxx.workers.dev`
4. App → 设置 → **数据源镜像** → 粘贴地址 → 保存
5. 首页点刷新；如果仍然失败，先浏览器打开一次 worker 地址确认返回 `biliboard proxy ok`

## 说明

- 接口路径原样透传：`/api/public/boards`、`/api/public/boards/{id}/issues`、
  `/api/public/boards/{id}/issues/{no}/rankings`、`/api/public/songs?search=`；
  封面 `/api/provider/biliimg/bvid/{bvid}` 也走同一条路。
- 缓存：接口 2 分钟，图片 1 天。想更新更快可以把 `cacheTtl` 改小。
- 免费额度：Workers 每天 10 万次请求，客户端自用完全够。
