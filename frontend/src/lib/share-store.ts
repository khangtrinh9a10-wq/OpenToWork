const SHARE_CACHE_NAME = "donateguard-share-target-v1";

export interface SharedPayload {
  title: string;
  text: string;
  url: string;
  images: File[];
}

export async function consumeSharedPayload(): Promise<SharedPayload | null> {
  if (typeof window === "undefined" || !("caches" in window)) {
    return null;
  }

  const cache = await caches.open(SHARE_CACHE_NAME);
  const metaResponse = await cache.match("/__shared_meta");
  if (!metaResponse) {
    return null;
  }

  const meta = (await metaResponse.json()) as {
    title?: string;
    text?: string;
    url?: string;
    images?: Array<{ key: string; name: string; type: string }>;
  };

  const files: File[] = [];
  for (const item of meta.images ?? []) {
    const fileRes = await cache.match(item.key);
    if (fileRes) {
      const blob = await fileRes.blob();
      files.push(new File([blob], item.name, { type: item.type || blob.type }));
    }
  }

  // Xóa sau khi đã tiêu thụ để tránh gửi lặp
  const keys = await cache.keys();
  await Promise.all(keys.map((k) => cache.delete(k)));

  return {
    title: meta.title ?? "",
    text: meta.text ?? "",
    url: meta.url ?? "",
    images: files,
  };
}
