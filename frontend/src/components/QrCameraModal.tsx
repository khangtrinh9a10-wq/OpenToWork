"use client";

import { useCallback, useEffect, useId, useRef, useState } from "react";
import { CameraOff, ImageUp, X } from "lucide-react";

interface QrCameraModalProps {
  open: boolean;
  onClose: () => void;
  onDecoded: (rawPayload: string) => void;
  onFallbackUpload: () => void;
}

interface Html5QrcodeLike {
  start: (...args: unknown[]) => Promise<unknown>;
  stop: () => Promise<void>;
  clear: () => void;
  getState?: () => number;
}

function stopCameraSafely(
  scanner: Html5QrcodeLike | null,
  containerEl: HTMLElement | null
) {
  // Dừng mọi video track còn mở trong container để không giữ đèn camera
  if (containerEl) {
    const videos = containerEl.querySelectorAll("video");
    videos.forEach((video) => {
      const stream = video.srcObject as MediaStream | null;
      if (stream) {
        stream.getTracks().forEach((track) => {
          try {
            track.stop();
          } catch {
            // ignore
          }
        });
        video.srcObject = null;
      }
    });
  }

  if (!scanner) return;

  try {
    // Html5QrcodeScannerState: 2 = SCANNING, 3 = PAUSED
    const state = typeof scanner.getState === "function" ? scanner.getState() : 0;
    if (state === 2 || state === 3) {
      void scanner.stop().catch(() => {
        // Không gọi scanner.clear() lúc React unmount để tránh lỗi NotFoundError removeChild
      });
    }
  } catch {
    // Bỏ qua nếu scanner chưa kịp khởi động hoặc đã dừng
  }
}

export default function QrCameraModal({
  open,
  onClose,
  onDecoded,
  onFallbackUpload,
}: QrCameraModalProps) {
  const rawId = useId();
  const containerId = `qr-reader-${rawId.replace(/:/g, "")}`;
  const containerRef = useRef<HTMLDivElement | null>(null);
  const startedRef = useRef(false);
  const decodedThisSessionRef = useRef(false);
  const scannerRef = useRef<Html5QrcodeLike | null>(null);
  const onDecodedRef = useRef(onDecoded);
  onDecodedRef.current = onDecoded;

  const [cameraError, setCameraError] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);

  const handleSafeClose = useCallback(() => {
    const instance = scannerRef.current;
    scannerRef.current = null;
    startedRef.current = false;
    stopCameraSafely(instance, containerRef.current);
    onClose();
  }, [onClose]);

  const handleFallbackClick = useCallback(() => {
    handleSafeClose();
    // Chờ modal đóng xong hoàn toàn rồi mới mở hộp chọn tệp
    requestAnimationFrame(() => {
      onFallbackUpload();
    });
  }, [handleSafeClose, onFallbackUpload]);

  // Cho phép nhấn phím Esc để đóng modal an toàn
  useEffect(() => {
    if (!open) return;
    function onKeyDown(e: KeyboardEvent) {
      if (e.key === "Escape") {
        handleSafeClose();
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, handleSafeClose]);

  useEffect(() => {
    if (!open) return;

    let cancelled = false;
    decodedThisSessionRef.current = false;
    const containerEl = containerRef.current;
    setCameraError(null);
    setStarting(true);

    async function startScanner() {
      if (startedRef.current) return;
      startedRef.current = true;

      try {
        if (
          typeof window === "undefined" ||
          !navigator.mediaDevices ||
          !navigator.mediaDevices.getUserMedia
        ) {
          throw new Error(
            "Trình duyệt này hoặc kết nối không phải HTTPS không hỗ trợ mở camera trực tiếp."
          );
        }

        const { Html5Qrcode } = await import("html5-qrcode");
        if (cancelled || !containerRef.current) {
          startedRef.current = false;
          return;
        }

        const scanner = new Html5Qrcode(containerId) as unknown as Html5QrcodeLike;
        scannerRef.current = scanner;

        await scanner.start(
          { facingMode: "environment" },
          {
            fps: 10,
            qrbox: { width: 240, height: 240 },
            aspectRatio: 1,
          },
          (decodedText: string) => {
            if (cancelled || decodedThisSessionRef.current) return;
            decodedThisSessionRef.current = true;
            const instance = scannerRef.current;
            scannerRef.current = null;
            startedRef.current = false;
            stopCameraSafely(instance, containerRef.current ?? containerEl);
            onDecodedRef.current(decodedText);
          },
          () => {
            // Bỏ qua khung hình chưa nhận diện được QR
          }
        );

        // Nếu người dùng đã đóng modal trong lúc start() đang chờ cấp quyền
        if (cancelled) {
          const instance = scannerRef.current;
          scannerRef.current = null;
          startedRef.current = false;
          stopCameraSafely(instance, containerRef.current ?? containerEl);
          return;
        }

        setStarting(false);
      } catch (err) {
        if (cancelled) return;
        const instance = scannerRef.current;
        scannerRef.current = null;
        startedRef.current = false;
        stopCameraSafely(instance, containerRef.current ?? containerEl);
        setStarting(false);

        const message = err instanceof Error ? err.message : String(err ?? "");
        if (
          message.includes("NotAllowedError") ||
          message.toLowerCase().includes("permission")
        ) {
          setCameraError(
            "Bạn chưa cấp quyền truy cập camera cho trình duyệt. Bạn có thể cấp quyền lại hoặc tải ảnh chứa mã QR."
          );
        } else {
          setCameraError(
            "Không thể khởi động camera trên thiết bị này (cần HTTPS hoặc trình duyệt chuẩn thay vì WebView). Hãy dùng nút tải ảnh QR bên dưới."
          );
        }
      }
    }

    void startScanner();

    return () => {
      cancelled = true;
      const instance = scannerRef.current;
      scannerRef.current = null;
      startedRef.current = false;
      stopCameraSafely(instance, containerEl);
    };
  }, [open, containerId]);

  if (!open) return null;

  return (
    <div
      onClick={(e) => {
        if (e.target === e.currentTarget) {
          handleSafeClose();
        }
      }}
      className="fixed inset-0 z-50 flex items-end justify-center bg-[#1f1b16]/50 p-4 sm:items-center"
      role="dialog"
      aria-modal="true"
      aria-labelledby="qr-modal-title"
    >
      <div className="w-full max-w-md rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5 shadow-lg">
        <div className="flex items-center justify-between gap-4 pb-4">
          <div>
            <h2
              id="qr-modal-title"
              className="text-[16px] font-medium text-[#1f1b16]"
            >
              Quét mã QR chuyển khoản
            </h2>
            <p className="mt-0.5 text-[13px] text-[#5e554a]">
              Đưa camera vào mã QR chuyển khoản ngân hàng trên bài đăng hoặc poster để kiểm tra số tài khoản
            </p>
          </div>
          <button
            type="button"
            onClick={handleSafeClose}
            aria-label="Đóng cửa sổ quét QR"
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-[#1f1b16]/10 text-[#5e554a] transition-colors duration-150 ease-calm hover:bg-[#efe9df] hover:text-[#1f1b16]"
          >
            <X className="h-4 w-4" strokeWidth={1.5} />
          </button>
        </div>

        {cameraError ? (
          <div className="rounded-xl border border-[#1f1b16]/10 bg-[#efe9df]/60 p-4">
            <div className="flex items-start gap-3">
              <CameraOff
                className="mt-0.5 h-5 w-5 shrink-0 text-[#7b7266]"
                strokeWidth={1.5}
              />
              <div className="space-y-3">
                <p className="text-[14px] leading-relaxed text-[#1f1b16]">
                  {cameraError}
                </p>
                <button
                  type="button"
                  onClick={handleFallbackClick}
                  className="inline-flex h-10 items-center gap-2 rounded-lg bg-[#1d4ed8] px-4 text-[14px] font-medium text-[#fdfbf7] transition-colors duration-150 ease-calm hover:bg-[#1e40af]"
                >
                  <ImageUp className="h-4 w-4" strokeWidth={1.5} />
                  <span>Chuyển sang tải ảnh QR</span>
                </button>
              </div>
            </div>
          </div>
        ) : (
          <div className="space-y-3">
            <div className="relative overflow-hidden rounded-xl border border-[#1f1b16]/10 bg-[#1f1b16]">
              <div
                ref={containerRef}
                id={containerId}
                className="min-h-[260px] w-full"
              />
              {starting && (
                <div className="absolute inset-0 flex items-center justify-center bg-[#1f1b16]/80 text-[13px] text-[#fdfbf7]">
                  Đang mở camera sau...
                </div>
              )}
            </div>
            <div className="flex items-center justify-between gap-3 text-[13px] text-[#5e554a]">
              <span>Giải mã chuỗi QR tại trình duyệt</span>
              <button
                type="button"
                onClick={handleFallbackClick}
                className="font-medium text-[#1d4ed8] hover:underline"
              >
                Tải ảnh QR thay thế
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
