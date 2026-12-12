/**
 * biliboard.uk 的 Cloudflare Worker 代理。
 *
 * 为什么需要它：站点开了 Cloudflare 人机验证之后，App 直连和 Android WebView
 * 都容易被拦（拿到的是「Just a moment...」挑战页）。Worker 运行在 Cloudflare
 * 自己的边缘节点上，请求是从 CF 网络内部发起的，实测不会被挑战 —— 于是它就成了
 * 一个稳定的出口：App 只要把数据源地址填成这个 Worker 的域名即可。
 *
 * 部署（5 步，免费额度够用）：
 *   1. 打开 https://dash.cloudflare.com/ → Workers & Pages → Create → Worker
 *   2. 把本文件内容整体粘进编辑器，Deploy
 *   3. 记下地址，形如 https://biliboard-proxy.<你的子域>.workers.dev
 *   4. 打开 App → 设置 →「数据源镜像」，粘贴这个地址，保存
 *   5. 回首页点刷新
 *
 * 路由规则：路径原样透传到 biliboard.uk，例如
 *   https://<worker>/api/public/boards  →  https://biliboard.uk/api/public/boards
 */

const UPSTREAM = "https://biliboard.uk";

const UA =
  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
  "Chrome/131.0.0.0 Safari/537.36";

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (url.pathname === "/" || url.pathname === "/health") {
      return new Response("biliboard proxy ok\n", {
        headers: { "content-type": "text/plain; charset=utf-8" },
      });
    }

    const target = UPSTREAM + url.pathname + url.search;
    const isImage = url.pathname.startsWith("/api/provider/biliimg/");

    // 接口缓存 2 分钟，图片缓存 1 天：既省回源次数，也不至于让榜单太旧
    const cacheTtl = isImage ? 86400 : 120;
    const cache = caches.default;
    const cacheKey = new Request(target, { method: "GET" });

    let upstream = await cache.match(cacheKey);
    if (!upstream) {
      upstream = await fetch(target, {
        headers: {
          "User-Agent": UA,
          "Accept": isImage ? "image/*,*/*" : "application/json",
          "Referer": UPSTREAM + "/",
        },
        cf: { cacheTtl, cacheEverything: true },
      });
      if (upstream.ok) ctx.waitUntil(cache.put(cacheKey, upstream.clone()));
    }

    const res = new Response(upstream.body, upstream);
    res.headers.set("Access-Control-Allow-Origin", "*");
    res.headers.set("Cache-Control", `public, max-age=${cacheTtl}`);
    return res;
  },
};
