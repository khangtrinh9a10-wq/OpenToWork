"use client";

import dynamic from "next/dynamic";
import { useRef, useState, type RefObject } from "react";
import {
  Camera,
  Globe,
  ImagePlus,
  Loader2,
  Plus,
  QrCode,
  SearchCheck,
  Trash2,
  X,
} from "lucide-react";
import {
  MAX_IMAGE_COUNT,
  validateImageFiles,
} from "@/lib/image-compress";
import {
  MAX_CAMERA_QR_COUNT,
  MAX_SCAN_URLS,
  cn,
  extractNormalizedUrls,
  stripUrlsFromCaption,
} from "@/lib/utils";

const QrCameraModal = dynamic(() => import("./QrCameraModal"), {
  ssr: false,
});

export interface ScannedQrItem {
  id: string;
  payload: string;
  scannedAtLabel: string;
}

interface ScanFormProps {
  text: string;
  onTextChange: (value: string) => void;
  deselectedUrls: Set<string>;
  onToggleUrlSelection: (canonicalUrl: string) => void;
  scannedQrs: ScannedQrItem[];
  onAddScannedQr: (payload: string) => void;
  onRemoveScannedQr: (id: string) => void;
  onClearScannedQrs: () => void;
  images: File[];
  onImagesChange: (files: File[]) => void;
  isLoading: boolean;
  isUrlLoading?: boolean;
  textInputRef?: RefObject<HTMLTextAreaElement | null>;
  onSubmit: () => void;
  onReset: () => void;
}

export function ScanForm({
  text,
  onTextChange,
  deselectedUrls,
  onToggleUrlSelection,
  scannedQrs,
  onAddScannedQr,
  onRemoveScannedQr,
  onClearScannedQrs,
  images,
  onImagesChange,
  isLoading,
  isUrlLoading = false,
  textInputRef,
  onSubmit,
  onReset,
}: ScanFormProps) {
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [cameraOpen, setCameraOpen] = useState(false);
  const [fileError, setFileError] = useState<string | null>(null);
  const [qrError, setQrError] = useState<string | null>(null);
  const [dragActive, setDragActive] = useState(false);

  const detectedUrls = extractNormalizedUrls(text);
  const selectedUrls = detectedUrls.filter(
    (u) => !deselectedUrls.has(u.canonicalUrl)
  );
  const urlLimitExceeded = selectedUrls.length > MAX_SCAN_URLS;
  const remainingCaption = stripUrlsFromCaption(text);

  const hasAnyInput =
    remainingCaption.length > 0 ||
    selectedUrls.length > 0 ||
    scannedQrs.length > 0 ||
    images.length > 0;

  const canSubmit = hasAnyInput && !urlLimitExceeded && !isLoading;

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

  function openCamera() {
    setQrError(null);
    if (scannedQrs.length >= MAX_CAMERA_QR_COUNT) {
      setQrError(
        `Đã đạt giới hạn tối đa ${MAX_CAMERA_QR_COUNT} mã QR quét từ camera trong một lượt kiểm tra.`
      );
      return;
    }
    setCameraOpen(true);
  }

  return (
    <section
      aria-label="Biểu mẫu kiểm tra bài kêu gọi từ thiện"
      className="rounded-2xl border border-[#1f1b16]/10 bg-[#fdfbf7] p-5 shadow-[0_1px_2px_rgba(31,27,22,0.04)] sm:p-6"
    >
      <div className="space-y-5">
        {/* Khu vực dán nội dung bài đăng hoặc nhiều liên kết HTTPS */}
        <div className="space-y-2">
          <div className="flex items-center justify-between gap-2">
            <label
              htmlFor="scan-text-input"
              className="text-[14px] font-medium text-[#1f1b16]"
            >
              Nội dung bài kêu gọi, liên kết công khai hoặc số tài khoản
            </label>
            {(text.trim().length > 0 ||
              scannedQrs.length > 0 ||
              images.length > 0) &&
              !isLoading && (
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
            ref={textInputRef}
            id="scan-text-input"
            rows={4}
            maxLength={12000}
            value={text}
            disabled={isLoading}
            onChange={(e) => onTextChange(e.target.value)}
            placeholder="Dán 1 hoặc tối đa 3 link chiến dịch (vd thiennguyen.app, quyhyvong.com, báo chí chính thống), nội dung bài đăng hoặc nhập ngân hàng kèm STK..."
            className="w-full resize-y rounded-xl border border-[#1f1b16]/15 bg-[#f7f4ee]/60 px-3.5 py-3 text-[14px] leading-relaxed text-[#1f1b16] placeholder:text-[#7b7266] transition-colors duration-150 ease-calm focus:border-[#1d4ed8] focus:bg-[#fdfbf7] focus:outline-none focus:ring-2 focus:ring-[#1d4ed8]/15 disabled:opacity-60"
          />

          {/* Danh sách liên kết tự động đồng bộ theo nội dung hiện tại (chỉ tải khi bấm Kiểm tra ngay) */}
          {detectedUrls.length > 0 && (
            <div className="space-y-2.5 rounded-xl border border-[#1d4ed8]/20 bg-[#eff6ff]/70 p-3.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <Globe
                    className="h-4 w-4 shrink-0 text-[#1d4ed8]"
                    strokeWidth={1.5}
                  />
                  <span className="text-[12px] font-medium text-[#1f1b16]">
                    Liên kết phát hiện ({selectedUrls.length}/
                    {Math.min(detectedUrls.length, MAX_SCAN_URLS)} được chọn ·
                    tối đa {MAX_SCAN_URLS} link/lượt)
                  </span>
                </div>
                <span className="text-[11px] text-[#5e554a]">
                  Chỉ tải trang khi bấm Kiểm tra ngay
                </span>
              </div>

              <ul className="space-y-1.5">
                {detectedUrls.map((item, idx) => {
                  const checked = !deselectedUrls.has(item.canonicalUrl);
                  return (
                    <li key={item.canonicalUrl}>
                      <label className="flex cursor-pointer items-start gap-2.5 rounded-lg border border-[#1d4ed8]/15 bg-[#fdfbf7] px-3 py-2 transition-colors hover:border-[#1d4ed8]/35">
                        <input
                          type="checkbox"
                          checked={checked}
                          disabled={isLoading}
                          onChange={() =>
                            onToggleUrlSelection(item.canonicalUrl)
                          }
                          className="mt-0.5 h-4 w-4 rounded border-[#1f1b16]/30 text-[#1d4ed8] focus:ring-[#1d4ed8]"
                        />
                        <div className="min-w-0 flex-1">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className="font-mono text-[11px] font-semibold text-[#5e554a]">
                              #{idx + 1}
                            </span>
                            <span className="rounded bg-[#1d4ed8]/10 px-1.5 py-0.5 font-mono text-[11px] font-medium text-[#1d4ed8]">
                              {item.domain}
                            </span>
                            {item.rawMatches.length > 1 && (
                              <span className="rounded bg-[#efe9df] px-1.5 py-0.5 text-[10px] text-[#5e554a]">
                                gộp {item.rawMatches.length} biến thể trùng
                              </span>
                            )}
                          </div>
                          <p className="mt-0.5 break-all font-mono text-[11px] text-[#5e554a]">
                            {item.displayPath}
                          </p>
                        </div>
                      </label>
                    </li>
                  );
                })}
              </ul>

              {urlLimitExceeded && (
                <p
                  role="alert"
                  className="rounded-lg border border-[#b45309]/30 bg-[#fffbeb] px-3 py-2 text-[12px] font-medium text-[#92400e]"
                >
                  Đang chọn {selectedUrls.length} liên kết (vượt mức tối đa{" "}
                  {MAX_SCAN_URLS} liên kết mỗi lượt). Vui lòng bỏ chọn bớt trước
                  khi kiểm tra — hệ thống không âm thầm bỏ qua liên kết của bạn.
                </p>
              )}

              {selectedUrls.length === 0 && remainingCaption.length === 0 && (
                <p className="text-[12px] text-[#7b7266]">
                  Tất cả liên kết đã được bỏ chọn. Hãy chọn ít nhất 1 liên kết
                  hoặc thêm nội dung/ảnh/QR để kiểm tra.
                </p>
              )}
            </div>
          )}
        </div>

        {/* Danh sách các mã QR đã quét từ camera (ẩn payload thô) */}
        {scannedQrs.length > 0 && (
          <div className="space-y-2.5 rounded-xl border border-[#1d4ed8]/25 bg-[#eff6ff] p-3.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <QrCode
                  className="h-4 w-4 shrink-0 text-[#1d4ed8]"
                  strokeWidth={1.5}
                />
                <span className="text-[13px] font-medium text-[#1f1b16]">
                  Mã QR đã quét từ camera ({scannedQrs.length}/
                  {MAX_CAMERA_QR_COUNT})
                </span>
              </div>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={
                    isLoading || scannedQrs.length >= MAX_CAMERA_QR_COUNT
                  }
                  onClick={openCamera}
                  className="inline-flex h-7 items-center gap-1 rounded-md border border-[#1d4ed8]/30 bg-[#fdfbf7] px-2.5 text-[12px] font-medium text-[#1d4ed8] hover:bg-[#dbeafe] disabled:opacity-50"
                >
                  <Plus className="h-3.5 w-3.5" strokeWidth={1.75} />
                  <span>Quét thêm QR</span>
                </button>
                <button
                  type="button"
                  disabled={isLoading}
                  onClick={() => {
                    setQrError(null);
                    onClearScannedQrs();
                  }}
                  className="inline-flex h-7 items-center gap-1 rounded-md border border-[#1f1b16]/15 bg-[#fdfbf7] px-2.5 text-[12px] text-[#5e554a] hover:bg-[#efe9df] disabled:opacity-50"
                >
                  <Trash2 className="h-3 w-3" strokeWidth={1.5} />
                  <span>Xóa hết mã QR</span>
                </button>
              </div>
            </div>

            <ul className="space-y-1.5">
              {scannedQrs.map((qr, idx) => {
                const isDuplicateOfEarlier = scannedQrs
                  .slice(0, idx)
                  .some((prev) => prev.payload === qr.payload);
                return (
                  <li
                    key={qr.id}
                    className="flex items-center justify-between gap-3 rounded-lg border border-[#1d4ed8]/15 bg-[#fdfbf7] px-3 py-2"
                  >
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="text-[12px] font-medium text-[#1f1b16]">
                          Mã QR #{idx + 1} (camera)
                        </span>
                        <span className="font-mono text-[11px] text-[#7b7266]">
                          đã nhận lúc {qr.scannedAtLabel}
                        </span>
                        {isDuplicateOfEarlier && (
                          <span className="rounded bg-[#fffbeb] px-1.5 py-0.5 text-[10px] font-medium text-[#92400e]">
                            Trùng mã đã quét trước đó
                          </span>
                        )}
                      </div>
                      <p className="text-[11px] text-[#5e554a]">
                        Đã nhận mã QR (đã ẩn mã gốc để bảo mật)
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={isLoading}
                      onClick={() => {
                        setQrError(null);
                        onRemoveScannedQr(qr.id);
                      }}
                      aria-label={`Xóa mã QR #${idx + 1}`}
                      className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md text-[#5e554a] hover:bg-[#1d4ed8]/10 hover:text-[#1f1b16]"
                    >
                      <X className="h-4 w-4" strokeWidth={1.5} />
                    </button>
                  </li>
                );
              })}
            </ul>
          </div>
        )}

        {qrError && (
          <p className="text-[13px] text-[#dc2626]" role="alert">
            {qrError}
          </p>
        )}

        {/* Vùng tải ảnh & quét camera */}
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

            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <button
                type="button"
                disabled={
                  isLoading || scannedQrs.length >= MAX_CAMERA_QR_COUNT
                }
                onClick={openCamera}
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl border border-[#1f1b16]/15 bg-[#fdfbf7] px-4 text-[14px] font-medium text-[#1f1b16] transition-colors duration-150 ease-calm hover:border-[#1f1b16]/30 hover:bg-[#efe9df]/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] disabled:opacity-50"
              >
                <Camera className="h-4 w-4 text-[#5e554a]" strokeWidth={1.5} />
                <span>
                  {scannedQrs.length > 0
                    ? "Quét thêm QR bằng camera"
                    : "Quét QR bằng camera"}
                </span>
              </button>

              <button
                type="button"
                disabled={isLoading || images.length >= MAX_IMAGE_COUNT}
                onClick={() => fileInputRef.current?.click()}
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl border border-[#1f1b16]/15 bg-[#fdfbf7] px-4 text-[14px] font-medium text-[#1f1b16] transition-colors duration-150 ease-calm hover:border-[#1f1b16]/30 hover:bg-[#efe9df]/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] disabled:opacity-50"
              >
                <ImagePlus
                  className="h-4 w-4 text-[#5e554a]"
                  strokeWidth={1.5}
                />
                <span>Chọn ảnh từ máy</span>
              </button>
            </div>

            <p className="text-center text-[12px] text-[#7b7266]">
              Hỗ trợ kéo thả tối đa 3 ảnh JPEG, PNG, WebP (≤ 5MB/ảnh), tự động
              tối ưu kích thước khi gửi qua 4G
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

          <p className="text-[12px] leading-relaxed text-[#7b7266]">
            Nên lưu ảnh gốc thay vì chụp màn hình để đối chiếu chính xác hơn;
            không tải ảnh chứa CCCD/hồ sơ bệnh án nhạy cảm.
          </p>
        </div>

        {/* Nút hành động chính */}
        <div className="space-y-2 pt-1">
          <button
            type="button"
            disabled={!canSubmit}
            onClick={onSubmit}
            className="inline-flex h-12 w-full items-center justify-center gap-2 rounded-xl bg-[#1d4ed8] px-5 text-[15px] font-medium text-[#fdfbf7] transition-colors duration-150 ease-calm hover:bg-[#1e40af] active:scale-[0.99] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1d4ed8] focus-visible:ring-offset-2 disabled:cursor-not-allowed disabled:bg-[#efe9df] disabled:text-[#7b7266]"
          >
            {isLoading ? (
              <>
                <Loader2
                  className="h-4 w-4 animate-spin"
                  strokeWidth={1.75}
                />
                <span>
                  {isUrlLoading
                    ? "Đang đọc nội dung trang và đối chiếu..."
                    : "Đang đối chiếu nguồn chính thống..."}
                </span>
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
      </div>

      <QrCameraModal
        open={cameraOpen}
        onClose={() => setCameraOpen(false)}
        onDecoded={(payload) => {
          onAddScannedQr(payload);
          setCameraOpen(false);
        }}
        onFallbackUpload={() => fileInputRef.current?.click()}
      />
    </section>
  );
}
