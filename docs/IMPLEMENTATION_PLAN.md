# Unified Document Viewer — Kế hoạch phân tích, thiết kế và triển khai

> Tài liệu này ghi lại kế hoạch ban đầu. Thiết kế đã triển khai và kết quả xác minh được cập nhật ở [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md), [TEST_CASES.md](TEST_CASES.md) và [README.md](../README.md).

## 1. Mục tiêu của bài toán

Scenario D thuộc domain Operate. Một nhân viên dealership cần tra cứu hồ sơ liên quan đến một phương tiện. Dữ liệu hiện nằm trong hai hệ thống riêng biệt: Sales System và Service System. Unified Document Viewer cung cấp điểm tra cứu tập trung bằng VIN (Vehicle Identification Number), tổng hợp kết quả từ hai hệ thống và hiển thị dưới dạng một danh sách tài liệu thống nhất.

Giải pháp cần chứng minh được khả năng tích hợp hệ thống, xử lý đồng thời các yêu cầu I/O, chuẩn hóa dữ liệu, ứng phó với lỗi từng nguồn, lưu trữ bền vững và kiểm chứng chất lượng của code được phát triển với AI.

Kết quả bàn giao cần phục vụ đồng thời bốn nhóm tiêu chí của đề bài:

| Nhóm đánh giá | Bằng chứng cần chuẩn bị |
|---|---|
| Problem Solving & System Design | System Design Document, sơ đồ kiến trúc, luồng dữ liệu, giả định và trade-off |
| Technical Execution | REST API chạy được, database, hai mock API, test nghiệp vụ và test tích hợp |
| AI Engineering & Verification | AI Collaboration Narrative, quyết định của người phát triển, ví dụ AI output đã được review và kiểm chứng |
| Communication & Presentation | README rõ ràng, kịch bản demo tái lập được, video 5–10 phút |

## 2. Phạm vi yêu cầu và giả định nghiệp vụ

### 2.1. Yêu cầu đã xác định từ đề bài

| ID | Yêu cầu | Tiêu chí kiểm chứng dự kiến |
|---|---|---|
| FR-01 | Một giao diện nhập VIN | Người dùng nhập VIN một lần, gửi một yêu cầu tìm kiếm |
| FR-02 | Backend gọi Sales API và Service API song song | Hai request được khởi tạo độc lập trước khi chờ kết quả; integration test chứng minh có đồng thời |
| FR-03 | Hiển thị danh sách tổng hợp từ hai hệ thống | Response có một tập hợp tài liệu chuẩn hóa; giao diện render một danh sách chung |
| DEL-01 | Chọn một service layer để triển khai đầy đủ | Backend có API và persistence; lớp client là test harness |
| DEL-02 | Có bộ test nghiệp vụ | Test thành công, dữ liệu rỗng, lỗi nguồn, validation, timeout, quy tắc tổng hợp |
| DEL-03 | Có tài liệu và video | Đủ ba artifact theo đề bài, có nội dung AI collaboration |

### 2.2. Các giả định cần ghi trong System Design Document

Phần Scenario D được cung cấp kết thúc ở câu yêu cầu số 3: “documents from both”. Vì vậy, việc đọc đủ nội dung gốc của Scenario D là bước xác nhận phạm vi đầu tiên khi có tài liệu đầy đủ. Kế hoạch dưới đây có thể triển khai dựa trên những giả định hợp lý, phù hợp hướng dẫn xử lý ambiguity của đề bài.

| ID | Giả định đề xuất | Lý do và tác động |
|---|---|---|
| A-01 | Người dùng là nhân viên dealership, mỗi lần tra cứu một VIN. | Giới hạn use case rõ ràng, cho phép tập trung vào aggregation. |
| A-02 | VIN được trim, chuyển thành chữ hoa, sau đó kiểm tra 17 ký tự ASCII `[A-HJ-NPR-Z0-9]`. Check digit và WMI nằm ngoài validation của bản đầu. | Chặn input sai hình thức, tương thích dữ liệu mock và giả định phạm vi thị trường toàn cầu. |
| A-03 | Mỗi upstream hỗ trợ tra cứu trực tiếp theo VIN và trả về JSON metadata. VIN không có tài liệu được biểu diễn bằng danh sách rỗng. | Xác định contract mock dễ tái lập. |
| A-04 | Tài liệu trong bản đầu gồm metadata như ID, tiêu đề, loại, thời gian tạo và nguồn. | Chi tiết preview, download hoặc nội dung file sẽ được bổ sung nếu phần đề bài đầy đủ yêu cầu. |
| A-05 | ID tài liệu chỉ duy nhất trong phạm vi hệ thống nguồn. | Hai hệ thống có thể sử dụng cùng ID cho hai tài liệu khác nhau. |
| A-06 | Sắp xếp tài liệu từ mới đến cũ theo thời điểm UTC. Khi thời điểm bằng nhau, dùng source và sourceDocumentId để đảm bảo thứ tự ổn định. | Kết quả nhất quán dù thời gian phản hồi của hai nguồn thay đổi. |
| A-07 | Một nguồn lỗi vẫn hiển thị kết quả nguồn thành công và trạng thái theo từng nguồn. | Tăng khả năng phục vụ khi một hệ thống gặp sự cố. |
| A-08 | Mỗi lần tìm kiếm thực hiện request mới đến cả hai upstream, lưu snapshot kết quả vào PostgreSQL. | Đảm bảo freshness và chứng minh persistence có mục đích rõ ràng. |
| A-09 | Demo sử dụng dữ liệu tổng hợp, chạy local với một dealership. Authentication, authorization, phân quyền tài liệu theo dealership thuộc phần mở rộng production. | Giữ phạm vi demo phù hợp yêu cầu triển khai một service layer. |
| A-10 | Mỗi nguồn trả về tập dữ liệu có kích thước nhỏ, không phân trang trong bản đầu. | Dễ kiểm tra tính đúng đắn của danh sách hợp nhất. Khi quy mô tăng cần xem xét pagination và giới hạn payload. |

Nếu tài liệu Scenario D đầy đủ bổ sung yêu cầu cụ thể về định dạng tài liệu, thao tác xem, lỗi, timeout hoặc UX, cập nhật bảng yêu cầu, contract và test tương ứng trước khi triển khai phần liên quan.

## 3. Lựa chọn service layer

### 3.1. Đề xuất triển khai backend

| Tiêu chí | Backend | Frontend |
|---|---|---|
| Gọi hai hệ thống thực sự song song | Thực hiện tại application service | Phụ thuộc mock backend |
| Database bền vững | Triển khai và kiểm chứng PostgreSQL | Backend giả lập |
| Error handling, timeout, observability | Kiểm chứng qua integration test | Chủ yếu kiểm chứng trải nghiệm hiển thị |
| Trải nghiệm người dùng | Giao diện tìm kiếm tối giản để test và demo | Có thể thiết kế trải nghiệm đầy đủ |

Backend phù hợp nhất với trọng tâm kỹ thuật của Scenario D. Deliverable sẽ là một ứng dụng REST hoàn chỉnh, tích hợp hai mock API qua HTTP, có database và bộ test. Client harness là một trang HTML nhỏ được phục vụ cùng ứng dụng, đủ nhập VIN, gọi endpoint và hiển thị kết quả. Các ví dụ `curl` và OpenAPI hỗ trợ kiểm chứng độc lập qua API.

### 3.2. Tech stack đề xuất

| Công nghệ | Vai trò và lý do |
|---|---|
| Java 21 LTS, Spring Boot | Backend, dependency injection, cấu hình HTTP, validation, quản lý lifecycle và test ecosystem |
| Maven Wrapper | Tái lập lệnh build và test, dễ chạy CI |
| Java HTTP Client (async), Jackson | Gọi mock API qua HTTP song song và chuyển đổi JSON về domain model |
| PostgreSQL | Lưu search snapshot, trạng thái từng nguồn và metadata tài liệu; hỗ trợ transaction và constraint |
| Spring JDBC / JdbcClient | Truy vấn và lưu dữ liệu với SQL minh bạch, phù hợp mô hình quan hệ nhỏ |
| Flyway | Quản lý phiên bản schema và tạo database tái lập được |
| WireMock | Hai upstream giả lập có contract riêng, hỗ trợ response thành công, lỗi và delay có kiểm soát |
| JUnit 5, AssertJ, Spring Boot Test, Testcontainers | Unit/integration test, cơ sở dữ liệu PostgreSQL thực và khả năng kiểm chứng tương tác HTTP |
| Spring Boot Actuator, Micrometer, logging có cấu trúc | Health check, metrics, correlation ID và quan sát quá trình xử lý |
| HTML, CSS, JavaScript thuần | Client harness nhỏ, không cần pipeline build frontend riêng |
| Docker Compose | Khởi động ứng dụng, database và hai mock API bằng cấu hình local thống nhất |

Chốt phiên bản Spring Boot, WireMock, PostgreSQL image và dependency tương thích ở bước khởi tạo; pin phiên bản trong cấu hình build để tái lập kết quả. Các lựa chọn kỹ thuật trên là đề xuất cho một project mới và sẽ được xác nhận theo môi trường phát triển thực tế.

## 4. Kiến trúc hệ thống đề xuất

```mermaid
flowchart LR
    U[Nhân viên dealership] --> UI[Search UI / API client]
    UI -->|GET /api/v1/vehicles/VIN/documents| C[REST Controller]
    C --> A[Document Aggregation Service]
    A -->|HTTP async| SC[Sales API Adapter]
    A -->|HTTP async| VC[Service API Adapter]
    SC --> S[Mock Sales System API]
    VC --> V[Mock Service System API]
    A --> N[Normalize, merge, deduplicate, sort]
    A --> R[Search Snapshot Repository]
    R --> DB[(PostgreSQL)]
    C --> O[Logs, metrics, health]
    A --> O
    SC --> O
    VC --> O
```

### 4.1. Trách nhiệm của từng thành phần

| Thành phần | Trách nhiệm |
|---|---|
| Client harness | Validate cơ bản để hỗ trợ UX, render loading, empty, success, partial, error; backend vẫn xác thực input |
| REST Controller | Nhận VIN, map HTTP request/response, trả lỗi có cấu trúc |
| VIN validation | Chuẩn hóa và kiểm tra VIN theo quy tắc đã thống nhất |
| Document Aggregation Service | Điều phối hai request song song, xác định trạng thái tổng thể và lưu snapshot |
| Sales API Adapter | HTTP request, timeout, mapping contract của Sales sang domain model |
| Service API Adapter | HTTP request, timeout, mapping contract của Service sang domain model |
| Document normalization/merge | Chuẩn hóa loại tài liệu, timestamp, source; loại trùng và sắp xếp theo quy tắc |
| Search Snapshot Repository | Lưu atomically search, source results và tài liệu; cung cấp persistence |
| Mock Sales và Mock Service | Hai hệ thống HTTP độc lập, fixture JSON khác nhau, kịch bản delay và lỗi |
| Observability | Theo dõi trạng thái, latency, số lỗi, correlation ID xuyên qua các thành phần |

### 4.2. Nguyên tắc tổ chức

- Một application service điều phối use case; controller không chứa logic tổng hợp.
- Hai upstream có adapter và DTO riêng để thay đổi contract một nguồn ít ảnh hưởng phần còn lại.
- Domain model chung chứa dữ liệu cần thiết để hiển thị. DTO của API và SQL mapping có trách nhiệm riêng.
- Repository xử lý persistence, transaction được mở sau khi có kết quả upstream.
- Dependency được inject, thời gian có thể kiểm soát trong test, cấu hình URL và timeout lấy từ cấu hình môi trường.
- Thiết kế theo quy mô một ứng dụng modular monolith. Có thể tăng số instance backend khi lưu lượng tăng.

## 5. Luồng dữ liệu chi tiết

```mermaid
sequenceDiagram
    actor U as Người dùng
    participant UI as Client harness
    participant API as REST API
    participant AG as Aggregation Service
    participant SA as Sales API
    participant SE as Service API
    participant DB as PostgreSQL
    U->>UI: Nhập VIN, tìm kiếm
    UI->>API: GET /api/v1/vehicles/{vin}/documents
    API->>API: Chuẩn hóa và validate VIN
    alt VIN không hợp lệ
        API-->>UI: 400 INVALID_VIN
    else VIN hợp lệ
        API->>AG: search(vin)
        par Sales request
            AG->>SA: Tra cứu tài liệu theo VIN
            SA-->>AG: Sales result hoặc lỗi
        and Service request
            AG->>SE: Tra cứu tài liệu theo VIN
            SE-->>AG: Service result hoặc lỗi
        end
        AG->>AG: Chuẩn hóa, hợp nhất, loại trùng, sắp xếp
        AG->>DB: Transaction lưu snapshot, source results, documents
        DB-->>AG: Commit
        AG-->>API: Search result + status
        API-->>UI: HTTP status + JSON
        UI-->>U: Danh sách tài liệu + trạng thái nguồn
    end
```

1. Người dùng nhập VIN và submit form. UI hiển thị loading trong lúc chờ response.
2. Backend chuẩn hóa VIN, xác thực, tạo `requestId` và `searchId` cho yêu cầu hợp lệ.
3. Aggregation Service khởi tạo cả Sales future và Service future trước khi chờ kết quả.
4. Mỗi adapter áp dụng deadline, kiểm tra HTTP status, parse JSON và kiểm tra các trường metadata bắt buộc.
5. Success hoặc failure của từng adapter được chuyển thành một `SourceResult`; lỗi của một adapter được cô lập để kết quả adapter còn lại được giữ lại.
6. Hợp nhất danh sách thành một tập hợp theo định danh `(source, sourceDocumentId)`, chọn bản ghi có timestamp mới nhất nếu nguồn lặp ID, sắp xếp theo timestamp giảm dần và tie-breaker.
7. Tính trạng thái tổng thể dựa trên trạng thái từng nguồn, bao gồm trường hợp danh sách rỗng.
8. Lưu search snapshot (kể cả hai nguồn lỗi), trạng thái từng nguồn và danh sách tài liệu bằng một transaction PostgreSQL. Nếu persistence lỗi, trả lỗi hệ thống thích hợp.
9. REST API trả kết quả và correlation ID. UI hiển thị một danh sách thống nhất, cảnh báo nguồn bị lỗi nếu có.

## 6. Quy tắc tổng hợp và xử lý lỗi

### 6.1. Trạng thái nguồn

- `SUCCESS` — API trả dữ liệu hợp lệ, bao gồm danh sách rỗng.
- `TIMEOUT` — nguồn vượt quá deadline.
- `ERROR` — lỗi kết nối, HTTP status ngoài contract, JSON sai hoặc thiếu metadata bắt buộc.

Chỉ một lỗi schema trong payload khiến nguồn đó được đánh dấu `ERROR`, nhằm tránh âm thầm bỏ sót tài liệu. Lỗi upstream được chuyển thành mã ổn định, tránh trả stack trace hay raw response body ra client.

### 6.2. Ma trận kết quả

| Sales | Service | HTTP | Trạng thái kết quả | Hành vi UI |
|---|---|---:|---|---|
| Success có tài liệu | Success có tài liệu | 200 | `COMPLETE` | Danh sách hợp nhất |
| Success rỗng | Success có tài liệu | 200 | `COMPLETE` | Danh sách từ Service |
| Success rỗng | Success rỗng | 200 | `COMPLETE` | Empty state: không tìm thấy tài liệu |
| Timeout/error | Success có tài liệu | 200 | `PARTIAL` | Kết quả từ Service và cảnh báo nguồn Sales |
| Success rỗng | Timeout/error | 200 | `PARTIAL` | Trạng thái kết quả chưa đầy đủ; cho phép tìm lại |
| Timeout/error | Timeout/error | 502 | `FAILED` | Thông báo hai nguồn không khả dụng, cho phép thử lại |
| Timeout | Timeout | 504 | `FAILED` | Thông báo hết thời gian chờ |
| VIN sai | Không gọi API | 400 | `INVALID_VIN` | Hướng dẫn nhập lại VIN |
| Persistence lỗi | Bất kỳ | 503 | `PERSISTENCE_UNAVAILABLE` | Thông báo dịch vụ tạm thời không khả dụng |

Ma trận đối xứng khi đổi vị trí Sales và Service. `PARTIAL` sử dụng HTTP 200 vì API có thể phục vụ một kết quả có ý nghĩa với thông tin completeness đi kèm. Quy tắc này được ghi rõ trong API contract để client không suy diễn từ số lượng tài liệu.

### 6.3. Luật xử lý duplicate

- Sales `id=123` và Service `id=123` là hai tài liệu có source khác nhau, cả hai được giữ lại.
- Hai bản ghi cùng source và cùng ID chỉ xuất hiện một lần; ưu tiên timestamp mới nhất.
- Nếu ID và timestamp cùng nhau nhưng metadata xung đột, giữ bản ghi xuất hiện đầu tiên trong payload và ghi metric cảnh báo dữ liệu duplicate. Quy tắc này là giả định có thể thay bằng quy tắc nghiệp vụ cụ thể khi có tài liệu nguồn đầy đủ.

### 6.4. Giới hạn thời gian và tài nguyên

- Deadline mặc định cho mỗi nguồn dự kiến 1.5 giây, có thể cấu hình; bao gồm thời gian gọi HTTP và nhận payload. Connect timeout cũng được cấu hình riêng trong giới hạn deadline.
- Hai nguồn được gọi đồng thời, thời gian chờ upstream gần với `max(latencySales, latencyService)` cộng overhead xử lý. Test xác nhận bằng việc hai request đều đến mock trước khi một trong số chúng được giải phóng.
- Sử dụng HTTP client có tái sử dụng connection và giới hạn tài nguyên xử lý đồng thời. Kiểm chứng timeout bao phủ những cuộc gọi chậm và việc hủy request hết deadline ở mức khả năng transport.
- Bản đầu không tự động retry upstream, tránh kéo dài latency và nhân tải khi nguồn lỗi. Người dùng có thể gửi một lần tìm kiếm mới.
- Aggregate latency target local cho fixture bình thường khoảng dưới 1 giây; với upstream timeout, kỳ vọng phản hồi gần 1.5 giây cộng khoảng xử lý và database. Đây là mục tiêu demo cần đo thực tế, gồm p50/p95, tỷ lệ partial và error.

## 7. Thiết kế API

### 7.1. REST endpoint chính

`GET /api/v1/vehicles/{vin}/documents`

Ví dụ VIN fixture tổng hợp `TEST1234567890123` (17 ký tự). GET đọc tài liệu tại thời điểm tìm kiếm; việc lưu snapshot là hoạt động truy vết nội bộ. Response sử dụng `Cache-Control: no-store` để tránh client tái sử dụng kết quả cũ trong use case yêu cầu gọi hai nguồn mỗi lần.

Ví dụ response (dữ liệu minh họa):

```json
{
  "searchId": "c22ced23-e446-4a29-8325-4ab01f3eb7c4",
  "requestId": "db3d731d-48ad-4fdb-9438-fad7a5bee1e0",
  "vin": "TEST1234567890123",
  "status": "COMPLETE",
  "searchedAt": "2026-01-15T09:00:00Z",
  "sources": [
    {"source": "SALES", "status": "SUCCESS", "documentCount": 1},
    {"source": "SERVICE", "status": "SUCCESS", "documentCount": 1}
  ],
  "documents": [
    {
      "id": "SERVICE:S-001",
      "sourceDocumentId": "S-001",
      "source": "SERVICE",
      "title": "Service invoice",
      "type": "SERVICE_INVOICE",
      "createdAt": "2025-12-12T10:30:00Z"
    },
    {
      "id": "SALES:D-001",
      "sourceDocumentId": "D-001",
      "source": "SALES",
      "title": "Sales agreement",
      "type": "SALES_AGREEMENT",
      "createdAt": "2025-11-10T08:00:00Z"
    }
  ]
}
```

Khi một nguồn lỗi, `status` là `PARTIAL` và object tương ứng trong `sources` có thêm `errorCode`, chẳng hạn `UPSTREAM_TIMEOUT`. `documentCount` tính sau bước loại trùng. Khi cả hai nguồn lỗi, trả `FAILED` với `documents: []`, cùng các source status và mã lỗi, theo HTTP status ở ma trận.

Ví dụ lỗi validation:

```json
{
  "requestId": "db3d731d-48ad-4fdb-9438-fad7a5bee1e0",
  "code": "INVALID_VIN",
  "message": "VIN must contain 17 valid characters."
}
```

OpenAPI sẽ mô tả path parameter, schemas, response sample, HTTP statuses, trạng thái từng nguồn và quy tắc lỗi. `GET /actuator/health` cung cấp health check; metrics sử dụng endpoint Actuator theo cấu hình local.

### 7.2. Contract của upstream mocks

Hai mock API chạy trên hai HTTP endpoint độc lập. Mỗi hệ thống có schema riêng để thể hiện mục đích của adapter.

**Sales System**

`GET /sales/vehicles/{vin}/documents`

```json
{
  "documents": [
    {
      "documentId": "D-001",
      "name": "Sales agreement",
      "category": "AGREEMENT",
      "uploadedAt": "2025-11-10T08:00:00Z"
    }
  ]
}
```

**Service System**

`GET /service/records?vin={vin}`

```json
{
  "records": [
    {
      "recordId": "S-001",
      "description": "Service invoice",
      "recordType": "INVOICE",
      "recordedOn": "2025-12-12T17:30:00+07:00"
    }
  ]
}
```

| Trường chuẩn | Sales | Service |
|---|---|---|
| sourceDocumentId | documentId | recordId |
| title | name | description |
| type | category | recordType |
| createdAt | uploadedAt | recordedOn |
| source | SALES | SERVICE |

`type` được map bằng bảng mapping theo nguồn, với giá trị `OTHER` cho loại mới chưa có mapping. Các trường ID, title, type code và timestamp phải hiện diện và hợp lệ; timestamp được chuẩn hóa thành UTC. Adapter test kiểm chứng sự khác nhau về format và time zone.

### 7.3. Bộ fixture demo

| VIN giả | Sales | Service | Kết quả mong đợi |
|---|---|---|---|
| `TEST1234567890123` | 2 tài liệu | 2 tài liệu | Complete, 4 tài liệu |
| `TEST1234567890124` | Rỗng | Rỗng | Complete, empty |
| `TEST1234567890125` | HTTP 500 | 2 tài liệu | Partial |
| `TEST1234567890126` | 2 tài liệu | Delay vượt deadline | Partial |
| `TEST1234567890127` | HTTP 500 | HTTP 503 | Failed, 502 |
| `TEST1234567890128` | Delay vượt deadline | Delay vượt deadline | Failed, 504 |
| `INVALID` | Không request | Không request | 400 |

Fixture sẽ lưu trong repo, không dùng tài liệu dealership thực. VIN hợp lệ khác có thể được mock trả danh sách rỗng theo contract đã chọn.

## 8. Thiết kế database

Database lưu một snapshot cho mỗi lần tìm kiếm, bao gồm kết quả, nguồn thành công/thất bại và thời điểm truy xuất. Dữ liệu này hữu ích cho việc truy vết lỗi, kiểm tra tính đầy đủ của kết quả và phân tích chất lượng tích hợp. Source systems vẫn cung cấp dữ liệu mới cho mỗi request.

```mermaid
erDiagram
    SEARCH_SNAPSHOT ||--|{ SOURCE_RESULT : contains
    SOURCE_RESULT ||--o{ DOCUMENT_SNAPSHOT : returns
    SEARCH_SNAPSHOT {
        uuid id PK
        uuid request_id UK
        varchar vin
        varchar status
        timestamptz searched_at
        bigint duration_ms
    }
    SOURCE_RESULT {
        uuid search_id PK, FK
        varchar source PK
        varchar status
        varchar error_code
        int document_count
        bigint duration_ms
    }
    DOCUMENT_SNAPSHOT {
        uuid search_id PK, FK
        varchar source PK, FK
        varchar source_document_id PK
        varchar title
        varchar type
        timestamptz created_at
    }
```

### 8.1. Ràng buộc dữ liệu

- `search_snapshot.id` là UUID, `request_id` duy nhất do backend sinh cho mỗi request.
- `source_result` có khóa chính `(search_id, source)` và liên kết `search_snapshot.id`.
- `document_snapshot` có khóa chính `(search_id, source, source_document_id)` và foreign key `(search_id, source)` tới `source_result`.
- Trường bắt buộc `NOT NULL`, ràng buộc trạng thái/source hợp lệ, count và duration không âm. `error_code` chỉ xuất hiện ở source thất bại.
- Timestamp dùng `timestamptz`; response API sử dụng ISO-8601 UTC.
- Index `(vin, searched_at)` trên `search_snapshot` hỗ trợ tra cứu lịch sử và kiểm chứng persistence; index trên foreign key đã được bao phủ bởi khóa chính khi phù hợp.
- Migration do Flyway quản lý. Database container dùng named volume để giữ dữ liệu qua restart.

### 8.2. Tính nhất quán và khả năng mở rộng

Ba nhóm bản ghi được ghi trong cùng transaction; nếu bất kỳ thao tác nào thất bại, rollback toàn bộ snapshot. Transaction được mở sau khi hoàn thành các HTTP request nhằm tránh giữ database connection trong lúc chờ network I/O.

Hai request tìm cùng VIN cùng lúc tạo hai snapshot độc lập. Tài liệu trong từng snapshot được bảo vệ bằng composite key; mỗi lần tìm kiếm có một search ID riêng. Dữ liệu lưu chứa metadata cần cho use case, giới hạn quyền truy cập DB và tránh giữ raw payload của upstream.

Snapshot tăng theo số lượng request và tài liệu. Production cần thống nhất retention window theo mục đích nghiệp vụ và chính sách dữ liệu, dọn hoặc phân vùng lịch sử khi quy mô tăng. Bản demo dùng fixture nhỏ và không tự xóa dữ liệu.

## 9. Giao diện demo

Client harness gồm một trang với input VIN, nút Search và một vùng kết quả. Bảng tài liệu có các cột `Document`, `Type`, `Source`, `Created at`. Một badge trạng thái trên mỗi nguồn giúp nhận biết completeness.

Các trạng thái cần thực hiện:

| Trạng thái | Hành vi |
|---|---|
| Initial | Ô nhập VIN và hướng dẫn ngắn |
| Loading | Hiển thị đang tìm kiếm, vô hiệu hóa submit trong lúc chờ |
| Complete | Một bảng tổng hợp và số lượng kết quả |
| Empty | Thông báo không tìm thấy tài liệu cho VIN, cả hai nguồn thành công |
| Partial | Hiển thị tài liệu đã tìm thấy, thông báo nguồn lỗi và khả năng tìm lại |
| Failed | Thông báo dịch vụ gặp lỗi, giữ VIN để thử lại |
| Invalid input | Thông báo validation cạnh input |

UI render dữ liệu từ API như text, không đưa trực tiếp tiêu đề nguồn vào HTML. Kết quả cũ được xóa hoặc đánh dấu đang cập nhật khi tìm VIN mới. Harness phục vụ cùng origin với backend giúp demo đơn giản và tránh cấu hình CORS không cần thiết. Dùng giao diện tiếng Anh cho phù hợp ngữ cảnh bài tuyển dụng.

## 10. Observability và các thuộc tính chất lượng

| Chủ đề | Triển khai bản đầu | Hướng mở rộng khi vận hành thực tế |
|---|---|---|
| Logging | Log có cấu trúc với requestId, source, status, duration, documentCount, errorCode | Tập trung log và thiết lập retention |
| Metrics | Search count/latency, upstream latency/error/timeout theo source, tỷ lệ partial, lỗi persistence | Dashboard, alert theo tỷ lệ lỗi và SLO |
| Correlation | Truyền `X-Request-ID` qua adapter tới upstream; đưa request ID vào response header/body | Trace phân tán qua OpenTelemetry khi có hạ tầng collector |
| Health | Liveness/readiness của app; DB ảnh hưởng readiness. Upstream outage được theo dõi bằng metric riêng | Giám sát từng integration và cảnh báo theo nguồn |
| Scalability | Backend stateless ở tầng HTTP, dùng connection pool và giới hạn concurrent outbound calls | Horizontal scaling, backpressure, bulkhead theo nguồn, xem xét rate limiting |
| Performance | Parallel I/O, timeout rõ ràng, không giữ transaction trong network call, indexes có mục đích | Pagination, kiểm soát kích thước response, benchmark và tối ưu theo số liệu |
| Reliability | Kết quả partial có trạng thái rõ ràng, rollback DB, request deadline | Circuit breaker, retry có giới hạn cho lỗi phù hợp, chính sách dữ liệu dự phòng khi nghiệp vụ yêu cầu |
| Maintainability | Adapter riêng từng nguồn, migration versioned, API contract, test nghiệp vụ | Contract test với hệ thống thật và CI tự động |
| Data protection | Fixture tổng hợp, giới hạn nội dung log, lưu metadata tối thiểu | Authentication, tenant isolation, phân quyền xem tài liệu, TLS, retention |

Metrics dùng các label có cardinality thấp như `source`, `status`, `error_code`. VIN, request ID và document ID nằm ngoài label metrics; log mặc định tránh ghi VIN đầy đủ, raw payload và URL nhạy cảm. Nếu demo dùng Actuator, giới hạn danh sách endpoint được expose theo môi trường.

## 11. Cấu trúc repo dự kiến

```text
Unified-Document-Viewer/
├── README.md
├── docs/
│   ├── IMPLEMENTATION_PLAN.md
│   ├── SYSTEM_DESIGN.md
│   ├── openapi.yaml
│   ├── TEST_CASES.md
│   └── VIDEO_SCRIPT.md
├── pom.xml
├── mvnw
├── mvnw.cmd
├── .mvn/
├── compose.yaml
├── Dockerfile
├── mocks/
│   ├── sales/
│   │   ├── mappings/
│   │   └── __files/
│   └── service/
│       ├── mappings/
│       └── __files/
└── src/
    ├── main/
    │   ├── java/.../documentviewer/
    │   │   ├── api/
    │   │   ├── application/
    │   │   ├── domain/
    │   │   ├── integration/sales/
    │   │   ├── integration/service/
    │   │   └── persistence/
    │   └── resources/
    │       ├── application.yml
    │       ├── db/migration/
    │       └── static/
    └── test/
        ├── java/.../documentviewer/
        └── resources/
```

Repo hiện là thư mục trống tại thời điểm lập kế hoạch. Cấu trúc này sẽ được điều chỉnh theo quy ước được thiết lập khi khởi tạo build. Các package và file chỉ được tạo khi có chức năng sử dụng thực tế.

## 12. Kế hoạch kiểm thử độc lập

### 12.1. Quy trình

1. Chốt acceptance criteria, assumption, API contract và bảng test case cùng lúc thiết kế.
2. Người/agent triển khai code dựa trên contract. Một agent kiểm thử ngang cấp hoặc quy trình kiểm thử độc lập viết test từ expected behavior, ưu tiên kiểm tra public API và dữ liệu DB. Giữ quyền quyết định nghiệp vụ ở người làm bài.
3. Chạy unit test và integration test. Khi phát hiện lỗi, lưu bằng chứng tái lập, phân tích nguyên nhân, sửa trong phạm vi yêu cầu rồi chạy lại test liên quan cùng regression suite.
4. Chạy full-stack local qua Docker Compose, kiểm tra request thực bằng `curl`, thao tác UI với fixture giả và đối chiếu database/log/metric.
5. Chuẩn bị bằng chứng test output, hạn chế rõ những ca chưa thực hiện hoặc bị môi trường chặn.

### 12.2. Danh sách test case mục tiêu

| ID | Nhóm | Tình huống | Kết quả cần xác nhận |
|---|---|---|---|
| TC-01 | Unit | VIN hợp lệ, chữ thường, whitespace | VIN chuẩn hóa đúng |
| TC-02 | Unit/API | Sai độ dài, ký tự I/O/Q, ký tự đặc biệt | 400; không gọi upstream; không lưu snapshot |
| TC-03 | Unit | Mapping DTO Sales và Service | Metadata chuẩn đúng, timestamp UTC |
| TC-04 | Unit | Loại tài liệu mới | Map `OTHER` theo contract |
| TC-05 | Unit | Hai nguồn cùng ID | Giữ đủ hai tài liệu |
| TC-06 | Unit | Duplicate ID trong một nguồn | Giữ bản mới nhất, count chính xác |
| TC-07 | Unit | Nhiều timestamp, timestamp bằng nhau | Sort giảm dần và tie-breaker ổn định |
| TC-08 | Integration | Hai nguồn đều có dữ liệu | 200 complete, dữ liệu hai nguồn, mỗi nguồn được gọi đúng một lần |
| TC-09 | Integration | Một nguồn rỗng, một nguồn có dữ liệu | 200 complete |
| TC-10 | Integration | Hai nguồn rỗng | 200 complete, `documents: []` |
| TC-11 | Integration | Sales lỗi, Service thành công; kiểm tra cả chiều ngược lại | 200 partial, chỉ dữ liệu nguồn thành công, errorCode đúng |
| TC-12 | Integration | Một nguồn timeout, nguồn còn lại rỗng/có dữ liệu | 200 partial trong giới hạn deadline |
| TC-13 | Integration | Hai nguồn lỗi | 502 failed, source statuses đầy đủ |
| TC-14 | Integration | Hai nguồn timeout | 504 failed |
| TC-15 | Integration | JSON sai/thiếu trường bắt buộc | Source `ERROR`, kết quả nguồn kia được giữ |
| TC-16 | Integration | Hai mock dùng latch/barrier kiểm tra đồng thời | Cả hai request thực sự bắt đầu trong khi request kia chưa kết thúc |
| TC-17 | DB integration | Complete/partial/failed | Snapshot, hai source results và documents được lưu chính xác trong PostgreSQL |
| TC-18 | DB integration | Giả lập lỗi khi ghi một phần snapshot | Rollback, 503, không có bản ghi dở dang |
| TC-19 | DB integration | Hai request đồng thời cùng VIN | Hai search IDs độc lập, không ghi đè và không vi phạm unique constraint |
| TC-20 | End-to-end | Restart ứng dụng/database với volume | Dữ liệu snapshot đã lưu vẫn tồn tại |
| TC-21 | End-to-end | Search lại cùng VIN sau khi thay mock fixture | Gọi lại cả hai upstream, lấy dữ liệu mới |
| TC-22 | UI | Complete/empty/partial/failed/invalid, lần tìm mới | Loading, danh sách và thông báo đúng; VIN hiển thị đúng; thao tác tìm lại hoạt động |
| TC-23 | API/observability | Kiểm tra correlation ID và metrics của request thành công/lỗi | Request ID nhất quán, metrics phân loại source/status đúng |
| TC-24 | Smoke/performance | Nhiều request nhỏ với mock latency cố định | Đo latency và lỗi; kiểm tra connection, queue, giới hạn concurrency và resource recovery |

Test đồng thời TC-16 dùng cơ chế đồng bộ tại hai mock server trong môi trường test, ví dụ hai request cùng đăng ký với barrier và chỉ trả response khi cả hai đã đến, có timeout để test kết thúc nếu implementation gọi tuần tự. Phương pháp này ổn định hơn việc chỉ assert tổng thời gian thực thi theo milliseconds. Có thể bổ sung đo latency với mock delay cố định để phục vụ demo.

### 12.3. Lệnh xác minh dự kiến

```bash
./mvnw clean verify
docker compose up --build -d
docker compose ps
curl -i http://localhost:8080/actuator/health
curl -i http://localhost:8080/api/v1/vehicles/TEST1234567890123/documents
curl -i http://localhost:8080/api/v1/vehicles/TEST1234567890125/documents
curl -i http://localhost:8080/api/v1/vehicles/INVALID/documents
```

Cần xác nhận prerequisites Java, Docker và port trước khi chạy. Lệnh test, port, endpoint metrics và cách query snapshot bằng `psql` sẽ được cập nhật trong README theo implementation thật. Bản kế hoạch này chưa có mã nguồn nên chưa có kết quả test thực tế.

## 13. Lộ trình triển khai theo milestone

Ước lượng dưới đây dành cho một người có kinh nghiệm backend, sử dụng AI hỗ trợ và dành thời gian review kỹ. Mỗi milestone kết thúc bằng deliverable có thể kiểm tra. Với môi trường đã có JDK/Docker, lịch dự kiến khoảng 4–5 ngày làm việc tập trung; thời gian sẽ điều chỉnh theo các yêu cầu Scenario D đầy đủ.

| Milestone | Công việc | Kết quả / điều kiện hoàn thành | Thời gian dự kiến |
|---|---|---|---|
| M0 — Requirements & Design | Xác nhận đề bài, assumption, chọn backend, model, API contract, diagram, test matrix ban đầu | SYSTEM_DESIGN.md bản đầu, OpenAPI draft, test plan | 4–6h |
| M1 — Foundation | Khởi tạo Java project, Git, Maven Wrapper, package, Docker/Compose, Flyway, PostgreSQL, health | App start được, migration chạy trên DB mới, build thành công | 4–6h |
| M2 — Integrations & Core | Tạo mock fixtures, hai adapter, VIN validation, mapping/dedup/sort, parallel orchestration, timeout và status policy | Gọi được hai API, test nghiệp vụ và luồng concurrency pass | 6–8h |
| M3 — REST & Persistence | Controller, response/error mapping, repository, transaction, API integration | API complete/partial/failed; snapshot commit/rollback đúng | 5–7h |
| M4 — Demo Harness & Observability | HTML client, loading/error/empty states, correlation, metrics, config | Trình duyệt sử dụng được, `curl` kiểm chứng luồng, log/metric quan sát được | 4–6h |
| M5 — Independent Verification | Chạy test matrix, review security/dữ liệu trong phạm vi, test restart, concurrency, smoke latency, sửa lỗi | Kết quả test ghi lại, các acceptance criteria được kiểm chứng | 5–7h |
| M6 — Submission | Hoàn thiện design/README/AI narrative, chạy setup từ clean state, quay video | Ba artifact nộp bài sẵn sàng, script demo đã chạy thử | 4–6h |

Các test theo từng milestone được xây dựng song song từ contract bởi quy trình kiểm thử độc lập. M5 dành cho rà soát toàn bộ và regression, không dồn toàn bộ việc viết test đến cuối.

Dependency hướng triển khai: M0 → M1 → M2 → M3 → M4 → M5 → M6. Có thể chuẩn bị test fixture và test matrix ngay từ M0. Nếu thiếu thời gian, ưu tiên đúng nghiệp vụ, persistence, parallel integration, test, tài liệu và demo. Các hạ tầng nâng cao như distributed tracing backend, dashboard riêng, circuit breaker và auth production nằm trong roadmap mở rộng.

## 14. Quản lý rủi ro và quyết định thiết kế

| Rủi ro | Tác động | Cách xử lý trong kế hoạch |
|---|---|---|
| Phần Scenario D còn thiếu | Có thể bỏ sót acceptance criteria | Xác nhận toàn văn, dùng requirements traceability để cập nhật design và tests |
| Gọi tuần tự dưới lớp async | Latency tăng, vi phạm FR-02 | Review cách tạo futures; test barrier ở HTTP boundary |
| Một nguồn lỗi làm hỏng cả request | Mất tài liệu có thể hiển thị | Mỗi adapter trả `SourceResult`; hợp nhất sau khi hoàn thành cả hai |
| Nhầm empty với partial | Người dùng hiểu sai tình trạng hồ sơ | Phân biệt source status và overall status, test trường hợp partial rỗng |
| ID trùng giữa hệ thống | Mất tài liệu | Composite identity source + ID |
| Mock và adapter cùng sai contract | Test tạo cảm giác đúng giả tạo | Test độc lập dựa vào contract; fixture riêng; kiểm chứng raw HTTP + JSON |
| Network chậm làm cạn tài nguyên | Request queue và latency tăng | Deadline có cấu hình, connection reuse, giới hạn concurrency, metric |
| Dữ liệu snapshot ghi dở | Audit thiếu nhất quán | Một transaction và rollback test trên PostgreSQL thật |
| AI tự thêm abstraction/dependency | Code khó giải thích, khó bảo trì | Chia task nhỏ, review diff, giữ phạm vi và kiểm chứng lý do dependency |
| Docker hoặc test môi trường khó tái lập | Người chấm không chạy được repo | Compose, Maven Wrapper, pin version, README và clean-start verification |
| Video vượt 10 phút | Thiếu nội dung đánh giá | Script 7–8 phút, chuẩn bị fixture và luyện trước khi quay |

## 15. AI Collaboration Narrative

Bài thi đánh giá khả năng người phát triển hướng dẫn AI, phân tích trade-off, xác minh đầu ra và chịu trách nhiệm về giải pháp. Narrative cần phản ánh công việc thực tế đã thực hiện.

### 15.1. Cách sử dụng AI theo từng giai đoạn

| Giai đoạn | AI hỗ trợ | Người phát triển quyết định và xác minh |
|---|---|---|
| Requirements | Tóm tắt requirement, gợi ý edge case và assumption | Xác định phạm vi, xác nhận yêu cầu thiếu, phê duyệt business rule |
| Design | Đề xuất kiến trúc, API contract, error matrix, data model | Chọn backend và stack, review parallelism, đánh giá persistence và partial failure |
| Implementation | Scaffold có kiểm soát, viết adapter/service/repository theo task đã chốt | Review từng diff và chạy build, hỏi AI giải thích logic phức tạp |
| Testing | Agent/quy trình độc lập tạo ca test từ contract, đề xuất lỗi biên | So sánh expected với requirement, chạy test thật, tái lập lỗi, kiểm chứng phần sửa |
| Debugging | Hỗ trợ đọc log, trace nguyên nhân và đề xuất sửa | Xác nhận nguyên nhân bằng bằng chứng, duyệt thay đổi, chạy regression |
| Documentation | Hỗ trợ trình bày system design, README và script video | So sánh tài liệu với code và kết quả test, đảm bảo có thể tự giải thích quyết định |

### 15.2. Cách giao task cho AI

Mỗi task cần nêu input, output, business rule, file/phạm vi thay đổi, acceptance criteria và cách verify. Ví dụ prompt dự kiến cho phần integration:

> Implement Sales and Service HTTP adapters using the approved OpenAPI contracts. Preserve source-specific DTOs and normalize successful responses into the common document model. Each adapter must return a typed source result for timeout, HTTP errors, and invalid JSON. Start both upstream calls before waiting for their combined results. Follow the existing repository structure, avoid extra features, and report the changed files and test results.

Ví dụ prompt kiểm thử độc lập:

> Based on the approved requirements and API contract, create automated tests for VIN validation, merge order, ID collisions, partial failure, timeout, and persistence. Verify concurrent upstream requests using a synchronization barrier. Test the public HTTP endpoint and database state using synthetic data. Report reproducible failures and expected versus actual results.

### 15.3. Bằng chứng nên lưu trong quá trình phát triển

- Viết nhật ký quyết định ngắn cho các thay đổi quan trọng với requirement, đề xuất của AI, quyết định cuối cùng, lý do và cách kiểm chứng.
- Dùng commit nhỏ theo milestone để nhìn lại sự tiến hóa của implementation và test. Hành động commit/push sẽ thực hiện khi được yêu cầu hoặc khi quy trình repo cho phép.
- Lưu một hoặc hai tình huống AI output thực sự có vấn đề hoặc cần điều chỉnh, kèm test hoặc log tái lập, code sửa và kết quả chạy lại.
- Tách các phần đã kiểm tra tự động, kiểm tra bằng `curl`, kiểm tra UI và phần còn chưa xác minh trong README.

### 15.4. Nội dung bắt buộc trong tài liệu nộp

**System Design Document:** dedicated section về Generative AI trong thiết kế, nêu prompt strategy, các phương án được cân nhắc, assumptions do người phát triển chốt và cách review kiến trúc.

**README:** dedicated AI Collaboration Narrative, nêu chiến lược giao việc, verification/refinement workflow, ví dụ cải tiến thực tế, test evidence và trách nhiệm với chất lượng cuối cùng. Nội dung nên có các tình huống thật và số liệu test đã chạy. Những ví dụ prompt trong plan là dự kiến sử dụng.

## 16. Kế hoạch ba artifact nộp bài

### Artifact 1 — System Design Document

`docs/SYSTEM_DESIGN.md` bằng tiếng Anh để thuận tiện cho người đánh giá. Cấu trúc đề xuất:

1. Problem statement and scope.
2. Functional requirements and documented assumptions.
3. Service layer choice and architectural decisions.
4. Architecture and sequence diagrams, component responsibilities.
5. Data flow, API contracts and database model.
6. Consistency, failure handling, concurrency and scalability.
7. Observability strategy.
8. Security/data handling and maintainability considerations.
9. Test and validation strategy, trade-offs and future improvements.
10. How GenAI assisted the design phase.

Đối chiếu tài liệu với code sau implementation, cập nhật mọi quyết định thay đổi. Mermaid hoặc sơ đồ render được giúp người đọc xem trực tiếp kiến trúc trên môi trường hỗ trợ Markdown.

### Artifact 2 — Working Code + Git repository

README tiếng Anh cần cho phép evaluator thiết lập và chạy project với các bước cụ thể:

- Giới thiệu dự án và lựa chọn backend.
- Prerequisites và hướng dẫn build/run bằng Maven Wrapper, Docker Compose.
- API endpoint, OpenAPI, fixture VIN và các ví dụ curl với expected response.
- Hướng dẫn mở client harness và kiểm tra trạng thái complete/partial/error.
- Hướng dẫn test, cấu hình môi trường, health, metrics và thông tin persistence.
- AI Collaboration Narrative và kết quả kiểm thử thực tế.
- Known limitations và assumptions liên quan đến phạm vi bài thi.

Repo cần build sạch, không yêu cầu thông tin đăng nhập production và không chứa secret hoặc dữ liệu người dùng thật. Các endpoint/config chứa trong README phải khớp với implementation. Chốt Git remote/submission theo hình thức được đề yêu cầu.

### Artifact 3 — Video 5–10 phút

Kịch bản đề xuất bằng tiếng Anh, khoảng 7 phút 45 giây:

| Thời lượng | Nội dung | Hình ảnh/bằng chứng |
|---|---|---|
| 0:00–0:35 | Giới thiệu bản thân, Scenario D, vấn đề nghiệp vụ | Tên dự án, mô tả ngắn vấn đề |
| 0:35–2:00 | System design, backend choice, component và data flow | Architecture + sequence diagram |
| 2:00–3:15 | Implementation highlights: adapter, parallel calls, status, persistence | Code chính, OpenAPI và DB schema |
| 3:15–5:15 | Live demo: VIN complete, partial, invalid; xác minh API và nguồn | Browser, curl, log/DB và test song song |
| 5:15–6:45 | AI collaboration story | Prompt/task thật, review diff, ví dụ bug sửa và regression test |
| 6:45–7:30 | Bài học, khó khăn, trade-off và khả năng mở rộng | Kết quả test và giới hạn thực tế |
| 7:30–7:45 | Kết luận | Repo, design document và hướng dẫn chạy |

Demo nên dùng các VIN có fixture cố định và chuẩn bị sẵn môi trường Docker. Đo hoặc trình bày bằng chứng parallelism thực, dùng trường hợp partial để thể hiện khả năng phục hồi. Chạy trước toàn bộ demo và kiểm tra thời lượng video; nội dung AI collaboration cần duy trì trong khoảng 1–2 phút như đề bài.

## 17. Definition of Done

Trước khi nộp bài, kiểm tra các điều kiện sau:

- [ ] Yêu cầu đầy đủ Scenario D đã được đối chiếu, assumptions được ghi trong System Design Document.
- [ ] Một lần tìm VIN hợp lệ gọi đúng hai mock API song song; có test concurrency độc lập xác nhận.
- [ ] Dữ liệu khác schema được chuẩn hóa, giữ provenance, loại trùng đúng và sắp xếp ổn định.
- [ ] UI hiển thị một danh sách; trạng thái complete, empty, partial, failed và invalid thể hiện chính xác.
- [ ] REST API và OpenAPI nhất quán về route, schema, HTTP status và lỗi.
- [ ] PostgreSQL lưu kết quả bền vững, migration và transaction rollback đã được xác minh.
- [ ] Unit/integration tests core nghiệp vụ chạy thành công; kết quả kiểm tra bằng `curl` và trình duyệt đã được ghi nhận.
- [ ] Timeout, latency, correlation ID, logs, metrics và health có thể kiểm tra trong môi trường demo.
- [ ] README đã được dùng để chạy project từ trạng thái sạch.
- [ ] System Design Document có diagram, components, data flow, tech justifications, observability và nội dung GenAI.
- [ ] README có AI Collaboration Narrative dựa trên dữ liệu thực của quá trình làm bài.
- [ ] Video nằm trong 5–10 phút và bao phủ mọi nội dung yêu cầu.
- [ ] Repo và các tài liệu nộp bài sẵn sàng cho evaluator truy cập theo hình thức yêu cầu.

## 18. Bước bắt đầu triển khai

Hoàn tất M0 trước khi viết phần nghiệp vụ: kiểm tra toàn văn Scenario D, xác nhận phạm vi backend với client harness, quy tắc VIN, metadata tài liệu, partial failure và persistence. Từ các quyết định đó, tạo System Design Document và API contract chính thức, sau đó khởi tạo project và tiến hành theo milestone. Tài liệu này là plan triển khai, chưa phải bằng chứng hoàn tất implementation hoặc test.
