"use client";

import dynamic from "next/dynamic";
import { useRef, useState } from "react";
import {
  Camera,
  ImagePlus,
  Loader2,
  QrCode,
  SearchCheck,
  Trash2,
  X,
} from "lucide-react";
import {
  MAX_IMAGE_COUNT,
  validateImageFiles,
} from "@/lib/image-compress";
import { SCAN_SAMPLES, type ScanSample } from "@/lib/samples";
import { cn } from "@/lib/utils";

const QrCameraModal = dynamic(() => import("./QrCameraModal"), {
  ssr: false,
});

interface ScanFormProps {
  text: string;
  onTextChange: (value: string) => void;
  qrRawPayload: string;
  onQrRawPayloadChange: (value: string) => void;
  images: File[];
  onImagesChange: (files: File[]) => void;
  isLoading: boolean;
  onSubmit: () => void;
  onSelectSample: (sample: ScanSample) => void;
  onReset: () => void;
}

export function ScanForm({
  text,
  onTextChange,
  qrRawPayload,
  onQrRawPayloadChange,
  images,
  onImagesChange,
  isLoading,
  onSubmit,
  onSelectSample,
  onReset,
}: ScanFormProps) {
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [cameraOpen, setCameraOpen] = useState(false);
  const [fileError, setFileError] = useState<string | null>(null);
  const [dragActive, setDragActive] = useState(false);

  const hasAnyInput =
    text.trim().length > 0 ||
    qrRawPayload.trim().length > 0 ||
    images.length > 0;

  function addFiles(incoming: FileList | File[]) {
    setFileError(null);
    const list = Array.from(incoming);
    const remainingSlots = MAX_IMAGE_COUNT - images.length;
    if (remainingSlots <= 0) {
      setFileError("Chỉ có thể đính kèm tối đa 3 ảnh cho mỗi lượt kiểm tra.");
      return;
    }

    const sliced = list.slice(0, remainingSlots);
    const { valid, error } = validateImageFiles(sliced);
    if (error) {
      setFileError(error);
      return;
    }

    onImagesChange([...images, ...valid]);
    if (list.length > remainingSlots) {
      setFileError("Đã chọn 3 ảnh đầu tiên (giới hạn tối đa 3 ảnh/lượt).");
    }
  }

  function removeImage(index: number) {
    setFileError(null);
    onImagesChange(images.filter((_, idx) => idx !== index));
  }

  return (
    <section
      aria-label="Biểu mẫu kiểm tra bài kêu gọi từ thiện"
      className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5 shadow-[0_1px_2px_rgba(31,27,22,0.04)] sm:p-6"
    >
      <div className="space-y-5">
        {/* Khu vực dán nội dung bài đăng */}
        <div className="space-y-2">
          <div className="flex items-center justify-between gap-2">
            <label
              htmlFor="scan-text-input"
              className="text-[14px] font-medium text-[#1f1b16]"
            >
              Nội dung bài kêu gọi hoặc số tài khoản
            </label>
            {hasAnyInput && !isLoading && (
              <button
                type="button"
                onClick={onReset}
                className="inline-flex h-8 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-md px-2 text-[13px] text-[#7b7266] transition-colors duration-150 ease-calm hover:bg-[#efe9df] hover:text-[#1f1b16]"
              >
                <Trash2 className="h-3.5 w-3.5" strokeWidth={1.5} />
                <span>Xóa trắng</span>
              </button>
            )}
          </div>
          <textarea
            id="scan-text-input"
            rows={4}
            maxLength={12000}
            value={text}
            disabled={isLoading}
            onChange={(e) => onTextChange(e.target.value)}
            placeholder="Dán nội dung bài đăng từ Facebook, Zalo, TikTok hoặc nhập tên ngân hàng kèm số tài khoản..."
            className="w-full resize-y rounded-xl border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3.5 py-3 text-[14px] leading-relaxed text-[#1f1b16] placeholder:text-[#7b7266] transition-colors duration-150 ease-calm focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15 disabled:opacity-60"
          />
        </div>

        {/* Hiển thị chuỗi QR đã quét (nếu có) */}
        {qrRawPayload && (
          <div className="flex items-center justify-between gap-3 rounded-xl border border-[#1d4ed8]/25 bg-[#eff6ff] px-3.5 py-2.5">
            <div className="flex min-w-0 items-center gap-2.5">
              <QrCode
                className="h-4 w-4 shrink-0 text-[#1d4ed8]"
                strokeWidth={1.5}
              />
              <div className="min-w-0">
                <p className="text-[13px] font-medium text-[#1f1b16]">
                  Đã nhận chuỗi mã QR từ camera
                </p>
                <p className="truncate font-mono text-[12px] text-[#5e554a]">
                  {qrRawPayload}
                </p>
              </div>
            </div>
            <button
              type="button"
              onClick={() => onQrRawPayloadChange("")}
              aria-label="Xóa mã QR đã quét"
              className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md text-[#5e554a] hover:bg-[#1d4ed8]/10 hover:text-[#1f1b16]"
            >
              <X className="h-4 w-4" strokeWidth={1.5} />
            </button>
          </div>
        )}

        {/* 1 vùng tải ảnh duy nhất + 2 nút cân xứng ngay dưới nhãn */}
        <div className="space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[14px] font-medium text-[#1f1b16]">
              Ảnh bài đăng hoặc ảnh mã QR
              <span className="ml-1.5 font-mono text-[12px] font-normal text-[#7b7266] tabular-nums">
                ({images.length}/{MAX_IMAGE_COUNT})
              </span>
            </span>
          </div>

          <div
            onDragOver={(e) => {
              e.preventDefault();
              setDragActive(true);
            }}
            onDragLeave={() => setDragActive(false)}
            onDrop={(e) => {
              e.preventDefault();
              setDragActive(false);
              if (!isLoading && e.dataTransfer.files?.length) {
                addFiles(e.dataTransfer.files);
              }
            }}
            className={cn(
              "space-y-3 rounded-xl border border-dashed p-3.5 transition-colors duration-150 ease-calm sm:p-4",
              dragActive
                ? "border-[#1d4ed8] bg-[#eff6ff]/60"
                : "border-[#1f1b16]/20 bg-[#f7f4ee]/50"
            )}
          >
            <input
              ref={fileInputRef}
              type="file"
              accept="image/jpeg,image/png,image/webp"
              multiple
              disabled={isLoading || images.length >= MAX_IMAGE_COUNT}
              onChange={(e) => {
                if (e.target.files?.length) {
                  addFiles(e.target.files);
                }
                e.target.value = "";
              }}
              className="sr-only"
              id="scan-images-input"
            />

            {/* Hai nút cân xứng: Quét QR bằng camera & Chọn ảnh từ máy */}
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <button
                type="button"
                disabled={isLoading}
                onClick={() => setCameraOpen(true)}
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl border border-[#1f1b16]/15 bg-[#fdfbf7] px-4 text-[14px] font-medium text-[#1f1b16] transition-colors duration-150 ease-calm hover:border-[#1f1b16]/30 hover:bg-[#efe9df]/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] disabled:opacity-50"
              >
                <Camera className="h-4 w-4 text-[#5e554a]" strokeWidth={1.5} />
                <span>Quét QR bằng camera</span>
              </button>

              <button
                type="button"
                disabled={isLoading || images.length >= MAX_IMAGE_COUNT}
                onClick={() => fileInputRef.current?.click()}
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl border border-[#1f1b16]/15 bg-[#fdfbf7] px-4 text-[14px] font-medium text-[#1f1b16] transition-colors duration-150 ease-calm hover:border-[#1f1b16]/30 hover:bg-[#efe9df]/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] disabled:opacity-50"
              >
                <ImagePlus className="h-4 w-4 text-[#5e554a]" strokeWidth={1.5} />
                <span>Chọn ảnh từ máy</span>
              </button>
            </div>

            <p className="text-center text-[12px] text-[#7b7266]">
              Hỗ trợ kéo thả tối đa 3 ảnh JPEG, PNG, WebP (≤ 5MB/ảnh), tự động tối ưu kích thước khi gửi qua 4G
            </p>

            {images.length > 0 && (
              <ul className="grid grid-cols-1 gap-2 pt-1 sm:grid-cols-3">
                {images.map((file, idx) => (
                  <li
                    key={`${file.name}-${idx}`}
                    className="flex items-center justify-between gap-2 rounded-lg border border-[#1f1b16]/10 bg-[#fdfbf7] px-3 py-2"
                  >
                    <div className="min-w-0">
                      <p className="truncate text-[13px] font-medium text-[#1f1b16]">
                        {file.name}
                      </p>
                      <p className="font-mono text-[11px] text-[#7b7266] tabular-nums">
                        {(file.size / 1024).toFixed(0)} KB
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={isLoading}
                      onClick={() => removeImage(idx)}
                      aria-label={`Gỡ ảnh ${file.name}`}
                      className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md text-[#7b7266] hover:bg-[#efe9df] hover:text-[#1f1b16]"
                    >
                      <X className="h-3.5 w-3.5" strokeWidth={1.5} />
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>

          {fileError && (
            <p className="text-[13px] text-[#dc2626]" role="alert">
              {fileError}
            </p>
          )}

          {/* Cảnh báo quyền riêng tư bắt buộc */}
          <p className="text-[12px] leading-relaxed text-[#7b7266]">
            Nên lưu ảnh gốc thay vì chụp màn hình để đối chiếu chính xác hơn; không tải ảnh chứa CCCD/hồ sơ bệnh án nhạy cảm.
          </p>
        </div>

        {/* Nút hành động chính: full-width 48px, dễ thao tác trên cả mobile lẫn desktop */}
        <div className="space-y-2 pt-1">
          <button
            type="button"
            disabled={!hasAnyInput || isLoading}
            onClick={onSubmit}
            className="inline-flex h-12 w-full items-center justify-center gap-2 rounded-xl bg-[#1d4ed8] px-5 text-[15px] font-medium text-[#fdfbf7] transition-colors duration-150 ease-calm hover:bg-[#1e40af] active:scale-[0.99] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] focus-visible:ring-offset-2 disabled:cursor-not-allowed disabled:bg-[#efe9df] disabled:text-[#7b7266]"
          >
            {isLoading ? (
              <>
                <Loader2 className="h-4 w-4 animate-spin" strokeWidth={1.75} />
                <span>Đang đối chiếu nguồn chính thống...</span>
              </>
            ) : (
              <>
                <SearchCheck className="h-4 w-4" strokeWidth={1.75} />
                <span>Kiểm tra ngay</span>
              </>
            )}
          </button>

          <p className="text-center text-[12px] text-[#7b7266]">
            Không bao giờ yêu cầu mật khẩu, mã OTP hay mã PIN ngân hàng
          </p>
        </div>

        {/* 4 nút 1-Click Sample chạy API thật */}
        <div className="border-t border-[#1f1b16]/10 pt-4">
          <p className="mb-2.5 text-[13px] font-medium text-[#5e554a]">
            Hoặc thử nhanh với 4 kịch bản thực tế (gửi kiểm tra thật)
          </p>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            {SCAN_SAMPLES.map((sample) => (
              <button
                key={sample.id}
                type="button"
                disabled={isLoading}
                onClick={() => onSelectSample(sample)}
                className="flex flex-col items-start rounded-xl border border-[#1f1b16]/10 bg-[#f7f4ee]/70 px-3.5 py-2.5 text-left transition-colors duration-150 ease-calm hover:border-[#1f1b16]/25 hover:bg-[#efe9df]/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] disabled:opacity-50"
              >
                <span className="text-[13px] font-medium text-[#1f1b16]">
                  {sample.label}
                </span>
                <span className="mt-0.5 line-clamp-1 text-[12px] text-[#7b7266]">
                  {sample.scenario}
                </span>
              </button>
            ))}
          </div>
        </div>
      </div>

      <QrCameraModal
        open={cameraOpen}
        onClose={() => setCameraOpen(false)}
        onDecoded={(payload) => {
          onQrRawPayloadChange(payload);
          setCameraOpen(false);
        }}
        onFallbackUpload={() => fileInputRef.current?.click()}
      />
    </section>
  );
}
