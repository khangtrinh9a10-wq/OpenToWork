const SHARE_CACHE_NAME = "donateguard-share-target-v1";

self.addEventListener("install", () => {
  self.skipWaiting();
});

self.addEventListener("activate", (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener("fetch", (event) => {
  const url = new URL(event.request.url);

  if (event.request.method === "POST" && url.pathname === "/share-target") {
    event.respondWith(
      (async () => {
        try {
          const formData = await event.request.formData();
          const title = String(formData.get("title") || "");
          const text = String(formData.get("text") || "");
          const sharedUrl = String(formData.get("url") || "");
          const rawFiles = formData.getAll("images");

          const cache = await caches.open(SHARE_CACHE_NAME);

          // Xóa dữ liệu chia sẻ cũ trước khi lưu phiên mới
          const existingKeys = await cache.keys();
          await Promise.all(existingKeys.map((key) => cache.delete(key)));

          const imageMeta = [];
          let index = 0;
          for (const entry of rawFiles) {
            if (entry instanceof File && entry.size > 0 && index < 3) {
              const fileKey = `/__shared_file_${index}`;
              await cache.put(
                fileKey,
                new Response(entry, {
                  headers: {
                    "Content-Type": entry.type || "image/jpeg",
                    "X-File-Name": encodeURIComponent(entry.name || `shared_${index}.jpg`),
                  },
                })
              );
              imageMeta.push({
                key: fileKey,
                name: entry.name || `shared_${index}.jpg`,
                type: entry.type || "image/jpeg",
              });
              index += 1;
            }
          }

          await cache.put(
            "/__shared_meta",
            new Response(
              JSON.stringify({
                title,
                text,
                url: sharedUrl,
                images: imageMeta,
                received_at: new Date().toISOString(),
              }),
              { headers: { "Content-Type": "application/json" } }
            )
          );
        } catch {
          // Vẫn chuyển hướng để trang share-target hiển thị thông báo fallback
        }

        return Response.redirect("/share-target?shared=1", 303);
      })()
    );
  }
});
