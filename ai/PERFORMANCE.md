# Báo cáo Hiệu năng & Bộ nhớ GPU — DonateGuard AI (`ai/PERFORMANCE.md`)

Tài liệu tổng hợp kết quả đo kiểm thực tế trên máy của Long (**Windows 11 AMD64, AMD Ryzen 9 5900HX, NVIDIA GeForce RTX 3060 Laptop GPU 6.144 MiB, driver 566.07, compute capability 8.6, Python 3.12.10**), đồng thời đối chiếu quá trình điều tra, sửa lỗi phình VRAM/Shared GPU Memory và kiểm thử bản clone sạch cho cả nhóm.

---

## 1. Môi trường & Bộ mẫu kiểm thử

- **Phần cứng & Hệ điều hành**: Windows 11 AMD64 · CPU 16 luồng · NVIDIA GeForce RTX 3060 Laptop GPU (`6144 MiB`, Compute `8.6`, Driver `566.07`)
- **Môi trường Python duy nhất**: `OpenToWork/.venv/Scripts/python.exe` (`Python 3.12.10`)
- **Phiên bản thư viện chính**:
  - **Baseline cũ (`ai/.venv`)**: `rapidocr-onnxruntime==1.4.4`, `onnxruntime==1.32.0`, `tesserocr==2.13.0`, `torch==2.15.0+cpu`, `sentence-transformers==6.3.0`
  - **Sau nâng cấp (`OpenToWork/.venv`)**: `rapidocr==3.10.1`, `onnxruntime-gpu==1.26.0` (CUDA 12.9 + cuDNN 9.29 trên máy NVIDIA; tự cài `onnxruntime==1.26.0` trên máy không GPU hoặc `DG_DEVICE=cpu`), `tesserocr==2.13.0`, `torch==2.15.0+cpu`, `sentence-transformers==6.3.0`
- **3 ảnh công khai chuẩn hóa (cache ngoài repo, kiểm chứng SHA-256)**:
  1. `redcross_1.png`: `93d88bd09bcdaaa13ac4d4e0bf12600da5a028f90be74bf1e330859aaa4d80d5`
  2. `redcross_2.png`: `912554656e52ef868243dd7b10636f17c55ce9d4f6781501bfefca01a37e6485`
  3. `chinhphu_3.jpg`: `7dcf09be1bb09c22f2959e6a70a6fcdbe0ac2e6b9f81131e23743d2b7db3fd87`
- **Các mẫu tổng hợp trong bộ nhớ**: Tiếng Việt có dấu (đo CER), nhiều STK/ngân hàng, giữ số `0` đầu, QR sai CRC, QR xoay 90°, ảnh nhỏ/mờ/không có QR, QR mâu thuẫn text, 2 QR/2 ảnh, ảnh cận ngưỡng 16 MP (`3900x3900`), text+ảnh và chỉ text (không lưu ảnh người dùng hay STK thật vào log/Git).

---

## 2. Phân tích nguyên nhân gốc sự cố `5919 MiB` VRAM + `5902 MiB` Shared GPU Memory

Trong lần chạy thử nghiệm ban đầu, tiến trình benchmark đã chạm **`5919 / 6144 MiB` Dedicated VRAM** và tràn **`~5902 MiB` Shared GPU Memory** (gây thoát tiến trình) vì **3 nguyên nhân kỹ thuật cộng hưởng**:

1. **Tạo CUDA context & workspace theo từng OS thread mới (`TestClient` / `anyio` threadpool)**:
   - Đo đối chứng trực tiếp (`diag_leak.py`): khi chạy 30 vòng bằng `ThreadPoolExecutor(max_workers=4)` (4 luồng tái sử dụng cố định), VRAM giữ phẳng **`947 MiB`**.
   - Nhưng khi gọi qua `TestClient` / `anyio.to_thread.run_sync()` (tạo các worker thread ngắn hạn khác nhau), mỗi thread mới làm ORT CUDA / cuDNN cấp phát thêm context/stream ~**`100 MiB/thread`**, tăng tuyến tính **`699 → 1197 → 1709 → 2219 MiB`** rồi tràn `BFCArena`.
   - **Cách sửa triệt để**: `ai/app/ocr.py` điều phối toàn bộ inference `RapidOCR` CUDA qua **1 executor đơn luồng cố định (`_CUDA_EXECUTOR`, `DG_OCR_CONCURRENCY=1`)**, đảm bảo mọi request HTTP dù từ `uvicorn` hay `TestClient` đều chạy trên **cùng 1 OS thread**. Kết quả kiểm chứng lại: **`727 → 937 MiB` phẳng tuyệt đối** qua 30 vòng `TestClient` và **`946,9 MiB` phẳng suốt 100 request soak**.

2. **Nhân đôi session trong bộ profiling cũ & cấu hình arena mặc định quá rộng**:
   - `_profile_ort_stages()` trước đây mở đồng thời 3 session profiling CUDA mới trong khi vẫn giữ 3 session suy luận đang sống (`6` CUDA arena cùng lúc), kết hợp `Rec.rec_batch_num=16`, `cudnn_conv_use_max_workspace=1` và không giới hạn `gpu_mem_limit`.
   - **Cách sửa**: Tách ORT profiling sang **subprocess độc lập** (`--ort-profile-worker`) chỉ khởi chạy sau khi giải phóng OCR singleton ở tiến trình chính (`reset_runtime(); gc.collect()`); đặt mặc định `DG_OCR_BATCH_SIZE=4`, `cudnn_conv_algo_search=HEURISTIC`, `cudnn_conv_use_max_workspace=0`, và chuyển stage `Cls` (ảnh crop nhỏ `[batch, 3, 48, 192]`) sang **`CPUExecutionProvider`** (vừa bỏ hẳn arena CUDA thứ 3, vừa nhanh hơn `406,6 ms` cho 3 ảnh).

3. **Phân mảnh `BFCArena` giữa `kSameAsRequested` và `kNextPowerOfTwo` trên tensor `Rec` chiều rộng biến thiên**:
   - Thử nghiệm 150 lượt ảnh liên tiếp với `PP-OCRv6` `Rec` (`[batch, 3, 48, W]` có `W` thay đổi theo độ dài dòng chữ):
     - **`kSameAsRequested`**: Cấp phát khối theo đúng byte lẻ khiến các vùng nhớ trống không tái sử dụng được; ở trần `1280 MiB` và `1536 MiB` bị lỗi `BFCArena::AllocateRawInternal` (`Available memory of 0/16MB < 47MB`), ở trần `2048 MiB` tốn **`1397 MiB`** Dedicated VRAM (`144,18 s`).
     - **`kNextPowerOfTwo` kèm trần `gpu_mem_limit` chặt (`Det 512 MiB` + `Rec 1536 MiB`)**: Căn chỉnh các block về lũy thừa 2 giúp tái sử dụng triệt để bộ nhớ đệm trên các crop dài ngắn khác nhau. Kết quả suốt 120–150 lượt ảnh: **0 lỗi**, nhanh hơn (`97,98 s` / `139,13 s`), và thực tế chỉ dừng ở **`919–946,9 MiB` Dedicated VRAM** (thấp hơn `450+ MiB` so với `kSameAsRequested`).
   - *(Vẫn hỗ trợ biến `DG_OCR_ARENA_STRATEGY` nếu cần thử nghiệm chiến lược arena khác.)*

### Phân biệt 4 khái niệm bộ nhớ trong hệ thống

| Khái niệm | Bản chất trong DonateGuard AI | Biểu hiện đo được sau tối ưu |
|---|---|---|
| **Memory leak (Rò rỉ bộ nhớ)** | Bộ nhớ tăng đơn điệu theo số request và không quay lại mức ổn định | Đã loại bỏ hoàn toàn: từ request 1 → 25 → 50 → 75 → 100 giữ phẳng **`946,9 MiB` VRAM** và **`1472,4 MiB` RSS**. (Trước đó, leak đến từ per-thread CUDA context của `anyio`: `+100 MiB/req`). |
| **ORT BFC Memory Arena caching** | ONNX Runtime giữ lại các block VRAM đã cấp phát để tái sử dụng ngay ở request sau thay vì gọi `cudaMalloc`/`cudaFree` liên tục | Đạt trần ổn định tại **`944,9–946,9 MiB`** (Dedicated) ngay sau warmup/ảnh đầu tiên và giữ nguyên đến request thứ 100; về **`0 MiB`** khi thoát tiến trình. |
| **CUDA / cuDNN Workspace** | Bộ nhớ tạm nội bộ do kernel Conv/FFT/Reduce của cuDNN yêu cầu | Được kiểm soát bằng `cudnn_conv_algo_search=HEURISTIC` và `cudnn_conv_use_max_workspace=0`, không dùng workspace khổng lồ của chế độ `1`. |
| **Temporary activation tensors** | Tensor đầu vào/trung gian sinh ra theo `batch_size × chiều rộng dòng chữ` trong `Det`/`Rec` | Được chặn đỉnh bằng `DG_OCR_BATCH_SIZE=4` (thay vì `16`) và `DG_OCR_CONCURRENCY=1` tuần tự hóa qua `_CUDA_EXECUTOR`. |

---

## 3. Kết quả Sweep Batch Size, Đặt `Cls` & Tùy chọn CUDA EP (`1, 2, 4, 8`)

Tất cả phép thử chạy trong subprocess cô lập trên RTX 3060 với 3 ảnh công khai chuẩn hóa:

| Cấu hình thử nghiệm | `Cls` EP | `arena_extend_strategy` | `max_ws` | Trần `Det / Rec` | Median 3 ảnh (ms) | Dedicated VRAM (MiB) | Shared GPU Mem (MiB) | Ghi chú |
|---|---|---|---|---|---|---|---|---|
| Batch `1` | CPU | `kSameAsRequested` | `0` | `1280 MiB` | `5855,0` | `1099` | `78,0` | Overhead gọi kernel từng dòng lớn |
| Batch `2` | CPU | `kSameAsRequested` | `0` | `1280 MiB` | *Lỗi* | — | — | ORT 1.26.0 / cuDNN 9.29 lỗi `CUDNN_STATUS_EXECUTION_FAILED_CUDART` tại `ReduceMean.10` |
| Batch `4` (`Cls` CUDA) | CUDA | `kSameAsRequested` | `0` | `1280 MiB` | `2819,4` | `1227` | `78,0` | Tạo thêm arena CUDA thứ 3, chậm hơn `406,6 ms` |
| Batch `4` (`Cls` CPU, `ws=1`) | CPU | `kSameAsRequested` | `1` | `1280 MiB` | `2453,1` | `1197` | `78,0` | Chậm hơn nhẹ so với `ws=0` |
| Batch `4` (`Cls` CPU, `ws=0`) | CPU | `kSameAsRequested` | `0` | `1280 MiB` | `2412,8` | `1197` | `78,0` | Tốt ngắn hạn, nhưng phân mảnh `BFCArena` sau ~10–25 request dài |
| **Batch `4` (Mặc định sản xuất)** | **CPU** | **`kNextPowerOfTwo`** | **`0`** | **`512 / 1536 MiB`** | **`2540,7` (RapidOCR) / `3148,7` (HTTP)** | **`946,9`** | **`78,0`** | **Ổn định 100+ request, 0 OOM, < 1 GiB VRAM** |
| Batch `8` (`Cls` CPU) | CPU | `kSameAsRequested` | `0` | `1280 MiB` | `1692,1` | `1381` | `78,0` | Tuỳ chọn `DG_OCR_BATCH_SIZE=8` nếu ưu tiên tốc độ tối đa (`~1,35 GiB` VRAM) |

---

## 4. Vòng đời VRAM & Shared GPU Memory 9 mốc (RTX 3060 6GB)

Đo bằng `benchmark_ai.py --device cuda --embedding-device cpu --batch-size 4 --soak-requests 100 --profile-ort --include-e5`:

| Giai đoạn đo | GPU Total VRAM (`nvidia-smi`, MiB) | Process Dedicated VRAM (MiB) | Process Shared GPU Memory (MiB) | Peak RAM RSS (MiB) |
|---|---:|---:|---:|---:|
| 1. Trước khi nạp model | `0` | `0,0` | `0,0` | `40,8` |
| 2. Sau khi nạp model + init warmup | `703` | `702,9` | `78,0` | `1193,6` |
| 3. Sau inference 1 ảnh | `945` | `944,9` | `78,0` | `1343,7` |
| 4. Sau warm-up (3 lượt) | `945` | `944,9` | `78,0` | `1346,8` |
| 5. Peak trong 30 lượt steady (3 ảnh) | `945` | `944,9` | `78,0` | `1358,6` |
| 6a. Concurrency `1` (8 reqs, 0 lỗi) | `947` | `946,9` | `78,0` | `1381,6` |
| 6b. Concurrency `2` (8 reqs, 0 lỗi) | `947` | `946,9` | `78,0` | `1415,7` |
| 6c. Concurrency `4` (16 reqs, 0 lỗi) | `947` | `946,9` | `78,0` | `1472,4` |
| 7a. Soak request #1 | `947` | `946,9` | `78,0` | `1472,4` |
| 7b. Soak request #25 / #50 / #75 | `947` | `946,9` | `78,0` | `1472,4` |
| 7c. Sau **100 requests** (0 lỗi) | `947` | `946,9` | `78,0` | `1472,4` |
| 8. Cuối worker (sau nạp E5 CPU) | `121` | `120,9` | `74,0` | `2509,8` |
| 9. **Sau khi tiến trình benchmark thoát** | **`0`** | **`0,0`** | **`0,0`** | — |

> **Đạt mục tiêu 6 GB VRAM**: Mức bình thường & peak thực tế khi tải nặng chỉ **`~0,92 GiB` (`946,9 MiB`)**, thấp hơn rất nhiều ngưỡng mục tiêu `<= 3 GiB` bình thường / `<= 4 GiB` peak; Shared GPU Memory cố định ở mức tối thiểu của WDDM driver **`78 MiB`** (không phình theo thời gian); `0` CUDA OOM.

---

## 5. So sánh Trước / Sau toàn diện (Latency, Throughput, VRAM, RAM, Accuracy)

Tất cả cùng 3 ảnh công khai, cùng máy, chế độ nguồn cắm điện (3 warm-up + 30 lượt đo):

| Chỉ số | Baseline CPU (`ai/.venv`, `rapidocr-onnxruntime 1.4.4`) | Optimized CPU (`OpenToWork/.venv`, `DG_OCR_DEVICE=cpu`, `b=4`) | Optimized GPU RTX 3060 (`OpenToWork/.venv`, `DG_OCR_DEVICE=cuda`, `b=4`) | Mức cải thiện GPU vs Baseline |
|---|---:|---:|---:|---:|
| **Cold import** | `687,70 ms` | `1642,35 ms` | `1787,48 ms` | — |
| **Cold first `/v1/extract` (3 ảnh)** | `12961,00 ms` | `3898,48 ms` | **`3374,79 ms`** | **Nhanh hơn 3,84× (-74,0%)** |
| **Warm `/v1/extract` P50 (IQR)** | `6187,78 ms` (`540,60`) | `3540,81 ms` (`140,93`) | **`3148,67 ms`** (`194,40`) | **-49,1%** |
| **Warm `/v1/extract` Mean ± Std** | `6276,36 ± 391,22 ms` | `3536,02 ± 105,44 ms` | **`3205,06 ± 163,13 ms`** | **-48,9%** |
| **Warm `/v1/extract` P95** | `6944,44 ms` | `3726,62 ms` | **`3580,41 ms`** | **-48,4%** |
| **Soak 100 req P50 / P95** | *Chưa đo* | *Chưa đo* | **`3141,70 ms` / `3415,60 ms`** | **0 lỗi / 100 req** |
| **Tách tầng: `qr_decode` P50** | `34,20 ms` | `24,33 ms` | **`17,05 ms`** | **2,0× nhanh hơn** |
| **Tách tầng: `image_hash` P50** | `19,97 ms` | `19,22 ms` | **`13,51 ms`** | **1,48× nhanh hơn** |
| **Tách tầng: `tier1_tesserocr` P50** | `1413,14 ms` | `1232,53 ms` | **`1162,90 ms`** | **-17,7%** (tái dùng API theo thread) |
| **Tách tầng: `tier2_rapidocr` P50** | `6657,55 ms` | `3125,94 ms` | **`2540,74 ms`** | **2,62× nhanh hơn (-61,8%)** |
| **Throughput Concurrency 1 / 2 / 4** | `0,163` / `0,159` / `0,166 req/s` | `0,289` / `0,366` / `0,468 req/s` | **`0,328` / `0,486` / `0,506 req/s`** | **3,05× tại c=4** |
| **Concurrency 4 P95 latency** | `25319,70 ms` | `9204,02 ms` | **`8426,31 ms`** | **-66,7% (3,0× nhanh hơn)** |
| **Peak Dedicated VRAM** | `0 MiB` (CPU) | `0 MiB` | **`946,9 MiB`** (`0,92 GiB`) | Dưới ngưỡng 3 GiB |
| **Peak RAM RSS (OCR workload)** | — | `575,7 MiB` | `1472,4 MiB` *(+E5 cuối script: `2509,8`)* | — |
| **STK & QR extracted hashes (3 ảnh thật)** | 4 text STK *(gồm suy diễn `CT1111` cũ)*, 4 QR | **QR 4/4, OCR số 3/4** *(bỏ suy diễn `CT1111`, 0 STK thừa)* | **QR 4/4, OCR số 3/4** *(0 STK thừa)* | Tách chỉ số QR vs OCR độc lập |
| **Synthetic Vietnamese RapidOCR CER** | `0,1786` | **`0,0536`** | **`0,0536`** | **Giảm 3,3× lỗi ký tự** |

> **Ghi chú về mục tiêu P95 `< 3000 ms` cho 3 ảnh:** Với cấu hình mặc định tiết kiệm VRAM (`DG_OCR_BATCH_SIZE=4`), P95 `/v1/extract` đạt **`3580,41 ms`** (**giảm `48,4%`** so với Baseline CPU `6944,44 ms`, vượt xa mức mục tiêu giảm tối thiểu 40%). Điểm nghẽn còn lại của `/v1/extract` là **`tier1_tesserocr` chạy CPU tốn `~1,16 s` cho 3 ảnh** trước khi fallback sang RapidOCR; trong khi nếu người dùng chỉ cần tốc độ tối đa trên GPU (đặt `DG_OCR_BATCH_SIZE=8`), riêng RapidOCR GPU cho 3 ảnh chỉ còn **`1692,1 ms`** (ở mức `1381 MiB` VRAM).

---

## 6. Bằng chứng ORT Profiling & Đánh giá E5 riêng (`multilingual-e5-small`)

### Bằng chứng node thực thi CUDA (chạy trong subprocess độc lập `--ort-profile-worker`)
- **`Det` (`text_det`)**: `CUDAExecutionProvider`: **570 / 570 node** (`100%` trên GPU)
- **`Cls` (`text_cls`)**: `CPUExecutionProvider`: **6870 / 6870 node** (`100%` trên CPU — tránh arena CUDA thứ 3)
- **`Rec` (`text_rec`)**: `CUDAExecutionProvider`: **5430 node** · `CPUExecutionProvider`: **60 node** (`98,9%` trên GPU; `60` node CPU là các op điều khiển shape/nhẹ mặc định của ORT)

### Đánh giá `intfloat/multilingual-e5-small` (tách riêng khỏi `/v1/extract`, mặc định `DG_EMBEDDING_DEVICE=cpu`)
- **Thiết bị thực thi**: `cpu` (không chiếm VRAM của RTX 3060)
- **Warm Query Encode (N=10)**: P50 **`15,09 ms`**, P95 **`15,48 ms`**
- **Warm Passage Batch-12 Encode (N=10)**: P50 **`50,20 ms`**, P95 **`53,09 ms`**
- Độ trễ ~`15 ms/truy vấn` trên CPU Ryzen 9 hoàn toàn đủ nhanh nên giữ mặc định trên CPU là hợp lý nhất để nhường toàn bộ VRAM cho OCR và không bắt đồng đội cài PyTorch CUDA.

---

## 7. Thời gian cài đặt, Khởi động & Ma trận nền tảng kiểm chứng

### Cài đặt & Khởi động (`app.py`)
- **Bản clone sạch (`requirements.txt` runtime, chế độ CPU, không cài dev/CUDA)**: **`233,12 s`** (`~3,9 phút`, với cache wheel local; `pip check` sạch; tự tạo `.venv` ở gốc và không tạo `ai/.venv`).
- **Tạo mới môi trường GPU (`requirements-dev.txt` + `onnxruntime-gpu[cuda,cudnn]==1.26.0`)**: ~`28 phút` khi tải mới toàn bộ wheel CUDA 12 / cuDNN 9 (~`1,8 GB` từ PyPI trên đường truyền tại thời điểm đo).
- **Lần khởi chạy thứ 2 (`ensure_ai_python`)**: **`0,82 s`** (trên `.venv` chính) và **`2,59 s`** (trên clean-clone CPU) — bỏ qua hoàn toàn `pip`.

### Mức độ kiểm chứng theo nền tảng
| Nền tảng / Chế độ | Trạng thái kiểm chứng | Kết quả |
|---|---|---|
| **Windows 11 x64 + RTX 3060 (`auto` / `cuda`)** | **Đã chạy thật** (Python 3.12.10, full stack + 100-req soak + ORT profile + `--doctor`) | Đạt (`946,9 MiB` VRAM, `Det/Rec` trên CUDA, `Cls/E5` trên CPU) |
| **Windows 11 x64 (`DG_DEVICE=cpu` & clean-clone CPU)** | **Đã chạy thật** (full 30-run benchmark + bản clone sạch ngoài repo) | Đạt (`0 MiB` VRAM, chỉ cài `onnxruntime==1.26.0`, P95 `3726,62 ms`) |
| **Linux x86_64 / macOS Apple Silicon (`arm64`, Python 3.12)** | **Chưa chạy thật trên máy thực** *(đã kiểm tra wheel `onnxruntime==1.26.0` qua `pip install --dry-run --only-binary=:all:` cho `manylinux_2_28_x86_64` và `macosx_14_0_arm64`, exit `0`; launcher hỗ trợ `bin/python`, `chmod +x mvnw`, XDG/macOS cache & `tarfile` path-traversal guard)* | Cần kiểm thử thực tế khi có máy Linux / Apple Silicon |
| **macOS Intel (`x86_64`, Python 3.12)** | **Không có wheel `onnxruntime==1.26.0`** *(đã kiểm tra bằng `pip install --dry-run --only-binary=:all: --platform macosx_14_0_x86_64 --python-version 3.12`: bản mới nhất trên PyPI là `1.23.2`)* | **Chưa hỗ trợ** với pin `requirements.txt` hiện tại; `app.py` báo lỗi điều kiện rõ ràng |

---

## 8. Giới hạn đã biết & Cách chuyển về CPU

1. **Giới hạn hiện tại**:
   - `tesserocr==2.13.0` trong `requirements.txt` chỉ được ghim cho `sys_platform == "win32" and python_version == "3.12"`; trên Linux/macOS hoặc Python khác 3.12, Worker tự động dựa vào Tier-2 `RapidOCR`.
   - Không đặt `DG_OCR_BATCH_SIZE=2` khi dùng `CUDAExecutionProvider` với `onnxruntime-gpu==1.26.0` + `cudnn 9.29` do lỗi `CUDNN_STATUS_EXECUTION_FAILED_CUDART` tại `ReduceMean.10` của mô hình SVTR (`batch=1, 4, 8` hoạt động bình thường; mặc định an toàn là `4`).
2. **Cách ép chạy CPU bất kỳ lúc nào**:
   - Thêm vào `.env` hoặc chạy trực tiếp trong shell:
     ```powershell
     $env:DG_DEVICE = "cpu"
     $env:DG_OCR_DEVICE = "cpu"
     python app.py
     ```
   - Chế độ này không dò `nvidia-smi`, không nạp CUDA/cuDNN DLL và giữ VRAM ở **`0 MiB`**.

---

## 9. Kết quả Benchmark HTTP Uvicorn thực tế sau tối ưu MVP (`_IMAGE_POOL` + `benchmark_ai.py --transport http`)

Đo lại bằng máy chủ **Uvicorn thực (`ai/run.py` trên cổng ephemeral)**, không chạy ảnh mồi trước request đầu tiên sau `/ready`, lấy mẫu GPU + RAM nền mỗi `200 ms`, và đối chiếu độc lập 4/4 cặp VietQR giải mã vs 3/4 cặp số OCR trực tiếp trên `chinhphu_3.jpg` (không còn suy diễn alias `CT1111`):

*(Đây là baseline phương pháp HTTP Uvicorn mới, tách riêng khỏi số đo `TestClient` ở các mục 4–5 phía trên.)*

| Chỉ số (`POST /v1/extract`, 3 ảnh công khai) | CPU HTTP (`DG_OCR_DEVICE=cpu`, `b=4`) | GPU RTX 3060 HTTP (`DG_OCR_DEVICE=cuda`, `b=4`) | Ghi chú |
|---|---:|---:|---|
| **Process start → `/ready`** *(gồm lifespan warmup)* | `2987,01 ms` | `4512,37 ms` | Khởi tạo & warmup ORT |
| **First request sau `/ready`** *(không ảnh mồi)* | `4741,56 ms` | `3307,69 ms` | Lần chạy thực đầu tiên |
| **Warm P50 (IQR), N=30** | `3306,35 ms` (`57,20`) | **`2940,21 ms`** (`18,94`) | Đã giảm dưới 3 s ở P50 |
| **Warm Mean ± Std, N=30** | `3326,55 ± 88,42 ms` | **`2958,72 ± 71,29 ms`** | 0 lỗi / 30 lượt |
| **Warm P95, N=30** | `3424,54 ms` | **`3057,53 ms`** | Còn vượt ngưỡng `3000 ms` `57,53 ms` |
| **Concurrency `1 / 2 / 4` (Throughput)** | `0,292 / 0,321 / 0,319 req/s` | `0,338 / 0,386 / 0,343 req/s` | 0 lỗi ở mọi mức |
| **Concurrency `4` P95 latency** | `12716,75 ms` | `12944,18 ms` | Tuần tự hóa GPU `c=1` |
| **Soak 100 req GPU P50 / P95** | — | `3139,29 ms` / `3508,28 ms` | **0 lỗi / 100 req**, 0 OOM |
| **Peak VRAM (sampler 200 ms / WDDM)** | **`0 MiB`** (`0,0 MiB`) | **`947 MiB`** (`938,9 MiB` Dedicated, `78,0 MiB` Shared) | Giữ phẳng từ req #1 → #100 |
| **Peak RAM RSS (OCR / +E5 cuối run)** | `261,6 MiB` / `1421,4 MiB` | `1445,6 MiB` / `2580,1 MiB` | — |
| **ORT Profiling (cô lập)** | — | `Det`: `570/570` CUDA · `Cls`: `6870/6870` CPU · `Rec`: `5430` CUDA / `60` CPU | Xác nhận GPU thực thi |
| **Chất lượng trích xuất `chinhphu_3.jpg` (tách độc lập)** | **QR 4/4 · OCR số 3/4 · Trùng 3/4** *(1 QR-only `CT1111`, 0 thừa)* | **QR 4/4 · OCR số 3/4 · Trùng 3/4** *(1 QR-only `CT1111`, 0 thừa)* | Không suy diễn `CT1111`, không `CONFLICT` oan |
| **Cảnh báo oan E5 trên câu không liên quan** | **0/2** (`UNVERIFIED`) | **0/2** (`UNVERIFIED`) | — |

> **Đánh giá trung thực mục tiêu `P95 warm GPU < 3000 ms`:** Song song hóa bước tiền xử lý + Tier-1 `tesserocr` qua `_IMAGE_POOL` đã kéo warm GPU HTTP P50 xuống **`2940,21 ms`** (`-208 ms` so với `3148,67 ms`) và P95 xuống **`3057,53 ms`** (`-523 ms` so với `3580,41 ms`), đồng thời giữ nguyên đỉnh VRAM **`947 MiB` (`< 1 GiB`)**. Tuy nhiên **`3057,53 ms` vẫn nhỉnh hơn ngưỡng `3000 ms` khoảng `57,5 ms`** vì 2 ảnh `redcross_1`/`redcross_2` không chứa STK nên vẫn phải chạy tuần tự qua Tier-2 RapidOCR GPU (`batch=4`) để bảo toàn độ nhạy. Về độ chính xác trên `chinhphu_3.jpg`, sau khi gỡ suy diễn mã văn bản `CT1111`, VietQR giải mã độc lập đạt **4/4**, OCR trích xuất chữ số độc lập đạt **3/4** (`0` số thừa, `0` số thiếu trong các cặp số) và đối chiếu sau xử lý khớp **3/4** không sinh `CONFLICT` oan.

### Đo kiểm tra lại sau vá lỗi P0/P1 (`post_fix_auto`, 3 ảnh HTTP, 3 warmup + 30 lượt + concurrency `4`)

Chạy trực tiếp `ai/scripts/benchmark_ai.py --transport http --device auto --warmup 3 --runs 30 --concurrency 4 --soak-requests 0 --label post_fix_auto` sau khi gỡ `CT1111` và vá race CUDA→CPU:

| Chỉ số (`post_fix_auto`) | Giá trị đo thực tế | Ghi chú |
|---|---:|---|
| **Thiết bị OCR trước → sau benchmark** | `cuda` → `cuda` | `fallback_reason = null` suốt 49 lượt HTTP |
| **Process start → `/ready`** | `4505,75 ms` | Bao gồm lifespan warmup ORT CUDA |
| **First request sau `/ready` (3 ảnh)** | `3297,05 ms` | Không ảnh mồi |
| **Warm P50 (IQR), N=30** | `3452,09 ms` (`812,67`) | 0 lỗi / 30 lượt |
| **Warm Mean ± Std / P95, N=30** | `3480,25 ± 491,66 ms` / `4346,97 ms` | Có tải nền phiên làm việc |
| **Concurrency `4` (16 reqs)** | `0,323 req/s` · P50 `11546,99 ms` · P95 `14022,65 ms` | **0 lỗi / 16 lượt** |
| **Peak VRAM / RSS (`_VramSampler` 200 ms)** | `939 MiB` (`938,9` Dedicated, `78,0` Shared) / `2521,8 MiB` | Về **`0 MiB`** sau khi thoát server |
| **Kiểm định cặp `chinhphu_3.jpg`** | **QR 4/4** (`0` thiếu, `0` thừa) · **OCR số 3/3** (`0` thiếu, `0` thừa) · **Trùng 3/4** | Đúng `UNVERIFIED` / `NO_CAMPAIGN` trên kho cục bộ |
