"use client";

import { useEffect } from "react";

export function ServiceWorkerRegister() {
  useEffect(() => {
    if (typeof window === "undefined" || !("serviceWorker" in navigator)) {
      return;
    }

    navigator.serviceWorker.register("/sw.js").catch(() => {
      // Bỏ qua âm thầm nếu môi trường không hỗ trợ SW (VD: WebView nội bộ)
    });
  }, []);

  return null;
}
