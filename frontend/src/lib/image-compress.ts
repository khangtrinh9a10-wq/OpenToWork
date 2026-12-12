const MAX_DIMENSION = 1280;
const JPEG_QUALITY = 0.85;
const ACCEPTED_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);
export const MAX_FILE_SIZE_BYTES = 5 * 1024 * 1024; // 5MB
export const MAX_IMAGE_COUNT = 3;

export function validateImageFiles(files: File[]): {
  valid: File[];
  error: string | null;
} {
  const valid: File[] = [];
  for (const file of files) {
    if (!ACCEPTED_TYPES.has(file.type)) {
      return {
        valid: [],
        error: "Chỉ chấp nhận ảnh định dạng JPEG, PNG hoặc WebP.",
      };
    }
    if (file.size > MAX_FILE_SIZE_BYTES) {
      return {
        valid: [],
        error: `Ảnh "${file.name}" vượt quá giới hạn 5MB.`,
      };
    }
    valid.push(file);
  }
  return { valid, error: null };
}

/**
 * Nén ảnh client-side về tối đa 1280px bằng <canvas> trước khi upload
 * giúp tránh nghẽn băng thông 4G mà vẫn giữ rõ mã QR và chữ trên poster.
 */
export async function compressImageForUpload(file: File): Promise<File> {
  if (typeof window === "undefined" || !ACCEPTED_TYPES.has(file.type)) {
    return file;
  }

  // Giữ nguyên ảnh nhỏ dưới 350KB để không làm giảm độ sắc nét QR
  if (file.size <= 350 * 1024) {
    return file;
  }

  return new Promise((resolve) => {
    const objectUrl = URL.createObjectURL(file);
    const img = new Image();

    img.onload = () => {
      URL.revokeObjectURL(objectUrl);
      const { naturalWidth: width, naturalHeight: height } = img;

      const scale = Math.min(1, MAX_DIMENSION / Math.max(width, height));
      const targetWidth = Math.max(1, Math.round(width * scale));
      const targetHeight = Math.max(1, Math.round(height * scale));

      const canvas = document.createElement("canvas");
      canvas.width = targetWidth;
      canvas.height = targetHeight;

      const ctx = canvas.getContext("2d");
      if (!ctx) {
        resolve(file);
        return;
      }

      ctx.drawImage(img, 0, 0, targetWidth, targetHeight);
      const outputType = file.type === "image/png" ? "image/png" : "image/jpeg";

      canvas.toBlob(
        (blob) => {
          if (!blob || blob.size >= file.size) {
            resolve(file);
            return;
          }
          const ext = outputType === "image/png" ? ".png" : ".jpg";
          const baseName = file.name.replace(/\.[^.]+$/, "");
          resolve(
            new File([blob], `${baseName}${ext}`, {
              type: outputType,
              lastModified: Date.now(),
            })
          );
        },
        outputType,
        outputType === "image/jpeg" ? JPEG_QUALITY : undefined
      );
    };

    img.onerror = () => {
      URL.revokeObjectURL(objectUrl);
      resolve(file);
    };

    img.src = objectUrl;
  });
}
