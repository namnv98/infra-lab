# Fencing token và chuyển giao leader: vấn đề và giải pháp chuẩn

> Tài liệu mô tả bài toán "leader cũ chưa biết mình đã mất quyền": vì sao lock/lease không đủ, cách dùng fencing token đúng ở từng loại storage, việc leader mới phải làm để tiếp quản an toàn, cách Raft, Paxos, Kafka, HDFS, Chubby, Elasticsearch giải quyết, và cách kiểm chứng thuật toán.

## Mục lục

1. [Bài toán](#1-bài-toán)
2. [Vì sao lock và lease không đủ](#2-vì-sao-lock-và-lease-không-đủ)
3. [Hai nhóm giải pháp: fence tài nguyên và fence node](#3-hai-nhóm-giải-pháp-fence-tài-nguyên-và-fence-node)
4. [Fencing token: định nghĩa và điều kiện](#4-fencing-token-định-nghĩa-và-điều-kiện)
5. [Nguồn cấp token](#5-nguồn-cấp-token)
6. [Kiểm tra token ở tầng lưu trữ](#6-kiểm-tra-token-ở-tầng-lưu-trữ)
7. [Side effect ra ngoài storage](#7-side-effect-ra-ngoài-storage)
8. [Leader mới phải khôi phục](#8-leader-mới-phải-khôi-phục)
9. [Đối chiếu với các hệ thống thực tế](#9-đối-chiếu-với-các-hệ-thống-thực-tế)
10. [Anti-pattern thường gặp](#10-anti-pattern-thường-gặp)
11. [Kiểm chứng](#11-kiểm-chứng)
12. [Checklist review thiết kế](#12-checklist-review-thiết-kế)
13. [Tài liệu tham khảo](#13-tài-liệu-tham-khảo)

---

## 1. Bài toán

Rất nhiều hệ thống cần **chỉ một node được làm một việc tại một thời điểm**:

- Một leader duy nhất ghi vào một partition hoặc một replicated log.
- Một job scheduler duy nhất chạy cron, tránh chạy trùng.
- Một worker duy nhất xử lý một tenant, một shard hoặc một file.
- Một tiến trình duy nhất được sửa một bản ghi tại một thời điểm, ví dụ trừ tồn kho hay sinh số hợp đồng.

Cách làm phổ biến là xin **lock** hoặc **lease** từ một dịch vụ điều phối: ZooKeeper, etcd, Consul, Redis, một bảng trong DB, hoặc đối tượng `Lease` của Kubernetes.

Yêu cầu cần đạt gọi là **mutual exclusion**: tại mọi thời điểm, không có hai node cùng tác động lên tài nguyên với tư cách người giữ quyền.

### 1.1 Kịch bản lỗi kinh điển

```mermaid
sequenceDiagram
  participant A as Client A (leader cũ)
  participant L as Lock service
  participant B as Client B (leader mới)
  participant S as Storage
  A ->> L: acquire lock
  L -->> A: OK (lease 10s)
  A ->> S: read x = 0
  Note over A: GC pause 15s
  Note over L: t=10s, lease của A hết hạn
  B ->> L: acquire lock
  L -->> B: OK (lease 10s)
  B ->> S: read x = 0
  B ->> S: write x = 2
  Note over A: t=15s, tỉnh dậy, vẫn tin mình giữ lock
  A ->> S: write x = 1
  Note over S: ❌ mất cập nhật của B, cả hai đã ghi với tư cách người giữ lock
```

Chỗ nguy hiểm: theo góc nhìn của A, A **chưa bao giờ làm gì sai**. A lấy được lock, đọc dữ liệu rồi ghi. A chỉ "ngủ" giữa hai bước, và không có cách nào biết mình đã ngủ bao lâu.

### 1.2 Các nguyên nhân khiến node mất quyền mà không biết

| Nguyên nhân                                                   | Độ dài có thể gặp              | Ghi chú                                                 |
|---------------------------------------------------------------|--------------------------------|---------------------------------------------------------|
| GC stop-the-world                                             | vài trăm ms tới hàng chục giây | Heap lớn, full GC, swapping                             |
| VM bị live-migrate hoặc bị đóng băng                          | vài giây                       | Hypervisor tạm dừng cả VM                               |
| Process bị `SIGSTOP`, laptop sleep, container bị throttle CPU | không giới hạn                 | cgroup CPU quota hết                                    |
| I/O đồng bộ bị treo                                           | vài giây tới vài phút          | Disk chậm, NFS treo, `fsync`                            |
| Network partition                                             | không giới hạn                 | Node vẫn chạy nhưng không liên lạc được với coordinator |
| Đồng hồ nhảy hoặc lệch                                        | tùy                            | NTP chỉnh giờ, leap second, VM resume                   |
| Message trễ trong mạng                                        | tùy                            | Gói tin của A tới storage **sau khi** B đã ghi          |

Dòng cuối cho thấy: kể cả khi A không pause, **một request A đã gửi đi từ trước** vẫn có thể tới storage muộn, sau khi B đã lên làm leader.

---

## 2. Vì sao lock và lease không đủ

### 2.1 Kiểm tra trước khi ghi vẫn hỏng (TOCTOU)

```java
if(lock.isStillHeld()){   // ✅ lúc này còn giữ lock
  // ← GC pause 15s có thể xảy ra ngay đây
  storage.

write(x);       // ❌ lúc này đã mất lock
}
```

Giữa lần kiểm tra và lần ghi luôn có một khoảng hở. Không đoạn code phía client nào lấp được khoảng hở này.

### 2.2 Lease dựa vào đồng hồ

Lease an toàn chỉ khi có đủ 3 giả định:

1. Đồng hồ các node lệch nhau trong một giới hạn biết trước.
2. Leader tự dừng **trước** khi lease hết hạn, có trừ hao độ lệch đồng hồ.
3. Mọi request leader đã gửi đi đều tới đích trước khi lease hết hạn.

Giả định 1 và 2 làm được tương đối, ví dụ dùng monotonic clock và chừa một khoảng an toàn. Giả định 3 thì **không đảm bảo được** trong mạng bất đồng bộ, và process pause phá cả giả định 2.

### 2.3 Lock service tốt cũng không cứu được

Kể cả ZooKeeper hay etcd, vốn linearizable và đúng tuyệt đối về mặt lock, cũng chỉ đảm bảo **sổ sách** của lock service là đúng. Chúng không kiểm soát được việc node A đã gửi gì tới storage.

> **Kết luận:** an toàn phải được **thực thi ở phía tài nguyên**, không thể chỉ dựa vào phía client.

### 2.4 Vậy có khóa phân tán "đúng" không?

Có, nhưng phạm vi đảm bảo hẹp hơn nhiều người nghĩ.

| Khóa phân tán đảm bảo                                                                              | Có không                                                      |
|----------------------------------------------------------------------------------------------------|---------------------------------------------------------------|
| **Sổ sách của lock service** đúng: tại mỗi thời điểm, theo lock service, chỉ có một người giữ lock | ✅ Có, nếu lock service linearizable (ZooKeeper, etcd, Consul) |
| **Hành động của người giữ lock lên tài nguyên bên ngoài** không bao giờ chồng lên nhau             | ❌ Không, nếu chỉ dựa vào riêng lock                           |

> **Không tồn tại khóa phân tán nào, tự nó, đảm bảo được mutual exclusion lên một tài nguyên bên ngoài** trong hệ thống có process pause và mạng bất đồng bộ.

#### Đây là giới hạn lý thuyết, không phải lỗi cài đặt

Mọi lock phải chọn một trong hai:

| Lựa chọn                                                                | Safety (không có hai người cùng giữ lock)    | Liveness (hệ thống luôn chạy tiếp được)           |
|-------------------------------------------------------------------------|----------------------------------------------|---------------------------------------------------|
| **Lock không bao giờ tự hết hạn**: chỉ nhả khi chính người giữ lock nhả | ✅                                            | ❌ Người giữ lock chết thì hệ thống treo vĩnh viễn |
| **Lock hết hạn theo timeout hoặc lease**                                | ❌ Có thể có hai người cùng tin mình giữ lock | ✅                                                 |

Lý do không có lựa chọn thứ ba: trong mạng bất đồng bộ, **không phân biệt được node đã chết với node chỉ đang chậm hoặc đang pause**. Đây cũng là gốc của kết quả bất khả FLP (Fischer, Lynch, Paterson, 1985). Muốn hệ thống chạy tiếp được thì lock service bắt buộc phải **đoán** người giữ lock đã chết, và đã đoán thì có lúc đoán sai.

Mọi lock dùng trong thực tế đều chọn cách hết hạn theo timeout. Vì vậy luôn có một khoảng thời gian mà **lock không bảo vệ được tài nguyên**, và phải có một cơ chế khác lấp khoảng đó.

#### Hai mục đích dùng lock

Theo cách phân loại của Kleppmann:

| Mục đích                        | Hậu quả khi hai node cùng chạy            | Ví dụ                                                                 | Cách làm                                                                                             |
|---------------------------------|-------------------------------------------|-----------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|
| **Hiệu năng (efficiency)**      | Chỉ tốn thêm tài nguyên, kết quả vẫn đúng | Sinh lại file cache, tính lại báo cáo, gửi thông báo không quan trọng | Lock đơn giản là đủ, Redis `SET NX` hay ShedLock đều được                                            |
| **Tính đúng đắn (correctness)** | Hỏng hoặc sai dữ liệu                     | Trừ tiền, trừ tồn kho, sinh số hợp đồng, chuyển trạng thái            | Lock **kết hợp** với việc tài nguyên tự từ chối yêu cầu cũ: fencing token, CAS, version, transaction |

Khi thiết kế, hãy tự hỏi: *"Nếu lock này bị hai người cùng giữ trong 30 giây thì chuyện gì xảy ra?"*

- Nếu câu trả lời là tốn thêm chút CPU, thì lock là để **tối ưu hiệu năng**.
- Nếu câu trả lời là sai dữ liệu, thì lock là vì **tính đúng đắn**, và **bắt buộc** phải có thêm cơ chế ở mục 4 tới 7.

#### Khi nào lock vẫn đúng tuyệt đối

Có hai trường hợp, và cả hai đều có chung một đặc điểm: **tài nguyên và lock nằm cùng một chỗ, được kiểm tra và ghi trong cùng một thao tác nguyên tử**.

1. **Tài nguyên nằm ngay trong lock service.** Ví dụ dùng `Txn` của etcd: `If(mình vẫn giữ lock).Then(ghi dữ liệu)`, xem mục 5.3.
2. **Lock và dữ liệu nằm trong cùng DB, cùng transaction.** Ví dụ `SELECT ... FOR UPDATE` rồi ghi các dòng liên quan trong cùng transaction đó. Nếu kết nối chết thì transaction bị rollback, nên không có thao tác ghi nào lọt ra.

Ở cả hai trường hợp, thứ thực sự đảm bảo an toàn là **phép ghi có điều kiện, nguyên tử, tại chính nơi lưu dữ liệu**. Lock chỉ là cái vỏ bên ngoài.

### 2.5 Áp dụng cho ứng dụng web và RDBMS (Spring, Postgres)

| Tình huống                                                          | Cách làm                                                                                                                                         | Đúng đắn?                                                                                                                  |
|---------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------|
| Thao tác chỉ ghi vào Postgres                                       | `SELECT ... FOR UPDATE` (JPA `@Lock(PESSIMISTIC_WRITE)`), `@Version` (optimistic locking), hoặc `UPDATE ... WHERE <điều kiện>` trong transaction | ✅ Không cần lock phân tán                                                                                                  |
| Cần tuần tự hóa theo một khóa nghiệp vụ, ví dụ theo `contract_id`   | `pg_advisory_xact_lock(hash)` ở đầu transaction                                                                                                  | ✅ Đúng với các ghi vào **chính Postgres** trong transaction đó, vì lock được nhả khi commit hoặc rollback                  |
| `pg_advisory_lock` cấp session                                      | Lock giữ theo kết nối                                                                                                                            | ⚠️ Kết nối trả về pool mà quên unlock thì lock bị giữ mãi. Kết nối chết thì lock tự nhả nhưng process vẫn có thể đang chạy |
| Job chạy trên nhiều instance (ShedLock, Redis lock, Quartz cluster) | Lock để tránh chạy trùng                                                                                                                         | ⚠️ Chỉ là tối ưu. Bản thân job phải **idempotent**, hoặc ghi có điều kiện như mục 6                                        |
| Side effect ra ngoài: gọi API, gửi email, ghi MinIO/S3, đẩy message | Outbox trong cùng transaction kết hợp relay idempotent và idempotency key                                                                        | ✅ Xem mục 7                                                                                                                |
| Dùng Redis lock để bảo vệ thao tác trừ tiền hay tồn kho             |                                                                                                                                                  | ❌ Phải chuyển phần an toàn xuống DB: CAS, version, `UPDATE ... WHERE balance >= :amount`                                   |

Ví dụ: trừ tồn kho mà không cần lock phân tán.

```sql
UPDATE inventory
SET quantity = quantity - :qty
WHERE product_id = :pid
  AND quantity >= :qty; -- 0 dòng → không đủ hàng, hoặc đã bị người khác trừ trước
```

Ví dụ: job chạy trên nhiều instance, dùng ShedLock để đỡ chạy trùng, còn DB đảm bảo tính đúng đắn.

```java

@Scheduled(cron = "0 0 * * * *")
@SchedulerLock(name = "accrueInterest", lockAtMostFor = "PT10M")  // chỉ để tối ưu
@Transactional
public void accrueInterest() {
  for (Contract c : repo.findDueForAccrual(today)) {
    // Idempotent: unique (contract_id, period) chặn ghi trùng kể cả khi hai instance cùng chạy
    int inserted = jdbc.update("""
      INSERT INTO interest_accrual (contract_id, period, amount)
      VALUES (?, ?, ?)
      ON CONFLICT (contract_id, period) DO NOTHING
      """, c.getId(), period, calc(c));
    if (inserted == 1) {
      repo.addInterest(c.getId(), calc(c));
    }
  }
}
```

> **Tóm lại:** khóa phân tán có tồn tại, nhưng chỉ dùng để **giảm** việc làm trùng chứ không **ngăn** được. Muốn ngăn thật thì nơi lưu dữ liệu phải tự kiểm tra trước khi ghi, bằng fencing token, CAS, version, ràng buộc unique hoặc transaction.

### 2.6 Vì sao Redis lock và Redlock không an toàn

Một câu: **Redis lock có thể cấp cùng một lock cho hai client, và khi chuyện đó xảy ra thì không có gì chặn client cũ lại.** Có bốn nguyên nhân độc lập, chỉ cần dính một là đủ hỏng.

| # | Nguyên nhân                              | Áp dụng cho                    | Hậu quả                                   |
|---|------------------------------------------|--------------------------------|-------------------------------------------|
| 1 | Không có fencing token                   | Mọi kiểu Redis lock            | Client bị pause ghi đè lên client mới     |
| 2 | Replication bất đồng bộ                  | Redis đơn + Sentinel / Cluster | Failover làm mất lock, hai client cùng giữ |
| 3 | Đồng hồ nhảy                             | Redlock                        | Lock hết hạn sớm, hai client cùng có đa số |
| 4 | Node restart mất dữ liệu chưa fsync      | Redlock                        | Giống #3                                  |

#### Nguyên nhân 1: không có fencing token

Cách lấy lock phổ biến:

```
SET lock:order:42 <giá-trị-ngẫu-nhiên> NX PX 30000
```

`<giá-trị-ngẫu-nhiên>` chỉ để client nhận ra lock của mình khi xóa. Nó **không tăng dần**, nên storage không biết ai mới, ai cũ.

```mermaid
sequenceDiagram
  participant A as Client A
  participant R as Redis
  participant B as Client B
  participant S as DB
  A ->> R: SET lock NX PX 30s
  R -->> A: OK (value=abc)
  Note over A: GC pause 40s
  Note over R: 30s trôi qua, key hết hạn
  B ->> R: SET lock NX PX 30s
  R -->> B: OK (value=xyz)
  B ->> S: write(x=2)
  Note over A: tỉnh dậy, vẫn tưởng mình giữ lock
  A ->> S: write(x=1)
  Note over S: ❌ DB nhận cả hai, không có gì để so sánh
```

Đây là kịch bản ở mục [4.1](#41-định-nghĩa), nhưng **thiếu tầng phòng thủ cuối cùng**: không có token thì DB không thể từ chối A.

> Tự sinh token bằng `INCR` trên Redis cũng không giải quyết được: bộ đếm đó cũng nằm trên Redis nên dính lỗi ở nguyên nhân 2, sau failover token có thể **lùi lại**.

#### Nguyên nhân 2: replication bất đồng bộ

Redis master trả `OK` cho client **trước** khi replica nhận được dữ liệu.

```mermaid
sequenceDiagram
  participant A as Client A
  participant M as Master
  participant RP as Replica
  participant B as Client B
  A ->> M: SET lock NX
  M -->> A: OK
  Note over M: 💥 crash trước khi gửi sang replica
  Note over RP: Sentinel promote replica lên master<br/>(replica KHÔNG có key lock)
  B ->> RP: SET lock NX
  RP -->> B: OK
  Note over A,B: ❌ A và B cùng giữ lock
```

Lệnh `WAIT` chỉ chờ replica nhận được dữ liệu. Nó không biến Redis thành hệ đồng thuận: khi failover, Sentinel vẫn có thể chọn đúng replica bị thiếu dữ liệu. etcd và ZooKeeper thì khác: lock chỉ được trả `OK` sau khi **đa số** node đã ghi (Raft / ZAB), nên leader mới chắc chắn có lock đó.

#### Nguyên nhân 3: Redlock tin vào đồng hồ

Redlock chạy trên N master độc lập (thường là 5). Client xin lock trên cả 5 node, được **≥ 3** thì coi như có lock. Cách này tránh được nguyên nhân 2, nhưng đổi lại phải **tin vào đồng hồ** của từng node.

```mermaid
sequenceDiagram
  participant A as Client A
  participant N12 as Node 1, 2
  participant N3 as Node 3
  participant N45 as Node 4, 5
  participant B as Client B
  A ->> N12: SET lock NX PX 30s
  A ->> N3: SET lock NX PX 30s
  Note over A: được 3/5 → có lock
  Note over N3: NTP chỉnh đồng hồ nhảy tới 30s<br/>→ key hết hạn ngay
  B ->> N3: SET lock NX PX 30s
  B ->> N45: SET lock NX PX 30s
  Note over B: được 3/5 → có lock
  Note over A,B: ❌ cả hai đều có đa số
```

Node 3 đóng vai trò "người bỏ phiếu hai lần". Redlock chỉ đúng khi có đủ ba giả định:

1. Đồng hồ các node lệch nhau không quá một giới hạn biết trước.
2. Độ trễ mạng không quá một giới hạn biết trước.
3. Process không bị pause quá lâu.

Hệ thống thực tế vi phạm được cả ba: NTP nhảy giờ, admin chỉnh giờ tay, VM bị migrate, GC pause, mạng nghẽn.

#### Nguyên nhân 4: node restart mất lock

Cấu hình mặc định `appendfsync everysec` chỉ fsync xuống đĩa mỗi giây.

1. A lấy được lock trên node 1, 2, 3.
2. Node 3 crash và restart, mất các ghi trong khoảng 1 giây cuối, trong đó có key lock.
3. B lấy được lock trên node 3, 4, 5. Cả hai đều có đa số, giống nguyên nhân 3.

Antirez đề xuất *delayed restart*: node khởi động lại phải chờ hết TTL rồi mới nhận request. Nhưng cách này lại là một **giả định về thời gian**, quay về nguyên nhân 3.

Ngoài ra, kể cả khi Redlock cấp lock đúng thì client vẫn có thể bị pause sau khi lấy lock, và vì Redlock không có token nên quay về nguyên nhân 1.

#### Gốc rễ: an toàn không được phụ thuộc vào thời gian

Theo Kleppmann, Redlock chỉ an toàn trong mô hình **đồng bộ** (synchronous model), tức là mạng, đồng hồ và process đều có giới hạn thời gian biết trước. Hệ thống thực tế thuộc mô hình **bán đồng bộ** (partially synchronous): thời gian *thường* có giới hạn, nhưng không đảm bảo lúc nào cũng thế.

Một thuật toán đúng đắn phải tách bạch:

- **Safety** (không có hai người cùng giữ lock): **không được** phụ thuộc vào thời gian.
- **Liveness** (hệ thống chạy tiếp được): được phép phụ thuộc vào thời gian.

Raft, ZAB, Paxos tuân theo nguyên tắc này: đồng hồ sai chỉ làm bầu leader chậm hơn, không sinh ra hai leader cùng term. Redlock đặt **safety** lên giả định thời gian, nên giả định sai là hỏng.

#### So sánh với etcd và ZooKeeper

|                                     | Redis `SET NX` + Sentinel  | Redlock                 | etcd / ZooKeeper                    |
|-------------------------------------|----------------------------|-------------------------|-------------------------------------|
| Đồng thuận                          | ❌ Replication async        | ❌ Các node độc lập      | ✅ Raft / ZAB, linearizable          |
| Fencing token                       | ❌                          | ❌                       | ✅ `revision` / `zxid`, tăng đơn điệu |
| Đồng hồ sai thì có hai người giữ lock? | Có thể                  | Có thể                  | Không, chỉ chậm hơn                 |
| Failover hoặc restart mất lock?     | Có thể                     | Có thể                  | Không, đã commit trên đa số         |
| Chặn được client bị pause?          | ❌                          | ❌                       | ❌ Tự nó thì không, nhưng có token để storage chặn |

Hàng cuối là điểm quan trọng: **etcd và ZooKeeper cũng không chặn được client bị pause** (mục [2.3](#23-lock-service-tốt-cũng-không-cứu-được)). Chúng chỉ hơn Redis ở chỗ cấp được token để storage tự chặn.

#### Khi nào dùng Redis lock được

Áp dụng câu hỏi ở mục [2.4](#24-vậy-có-khóa-phân-tán-đúng-không): *"Nếu hai người cùng giữ lock trong 30 giây thì sao?"*

| Mục đích                                                         | Dùng Redis lock?                                                                     |
|------------------------------------------------------------------|--------------------------------------------------------------------------------------|
| **Tối ưu hiệu năng**: tránh chạy trùng job, tránh sinh lại cache | ✅ `SET NX PX` trên một Redis là đủ. Redlock là thừa: tốn 5 node mà vẫn không an toàn |
| **Đúng đắn**: trừ tiền, tồn kho, chuyển trạng thái               | ❌ Không dựa vào lock. Phần an toàn đặt ở DB (mục [6](#6-kiểm-tra-token-ở-tầng-lưu-trữ)), Redis lock nếu có chỉ để giảm xung đột |

#### Lỗi hay gặp khi nhả lock

Nhả lock bằng `DEL` thẳng là sai:

```mermaid
sequenceDiagram
  participant A as Client A
  participant R as Redis
  participant B as Client B
  A ->> R: SET lock abc NX PX 30s
  Note over A: chạy chậm quá 30s, key hết hạn
  B ->> R: SET lock xyz NX PX 30s → OK
  A ->> R: DEL lock
  Note over R: ❌ A xóa mất lock của B
```

Phải kiểm tra value rồi mới xóa, gói trong một Lua script để nguyên tử:

```lua
if redis.call("GET", KEYS[1]) == ARGV[1] then
  return redis.call("DEL", KEYS[1])
else
  return 0
end
```

Script này chỉ sửa lỗi xóa nhầm. Bốn nguyên nhân ở trên **vẫn còn nguyên**.

### 2.7 Redisson watchdog: tự gia hạn lock có cứu được không?

Ngộ nhận phổ biến khi dùng Java/Spring: *"Redisson có watchdog tự gia hạn TTL, nên lock không bao giờ hết hạn khi mình còn đang chạy."*

#### Watchdog hoạt động thế nào

```java
RLock lock = redisson.getLock("order:42");

lock.lock();                          // KHÔNG truyền leaseTime → bật watchdog
// TTL mặc định 30s (lockWatchdogTimeout), cứ ~10s (1/3 TTL) gia hạn lại một lần

lock.lock(10, TimeUnit.SECONDS);      // CÓ truyền leaseTime → KHÔNG có watchdog, hết 10s là mất lock
```

Watchdog là một timer chạy nền trong JVM. Chừng nào JVM còn sống và thread còn giữ lock, nó còn gửi lệnh gia hạn TTL lên Redis.

#### Watchdog giải quyết được gì

Đúng **một** vấn đề: **job chạy lâu hơn TTL**. Không cần đoán trước job chạy bao lâu để đặt TTL, và client chết thật thì tối đa 30s sau lock tự nhả.

#### Watchdog không giải quyết được gì

| Tình huống                                    | Chuyện gì xảy ra                                                                                       |
|-----------------------------------------------|---------------------------------------------------------------------------------------------------------|
| GC stop-the-world dài hơn 30s                 | **Mọi** thread dừng, kể cả timer gia hạn. Lock hết hạn, client khác lấy lock                            |
| Network partition giữa client và Redis        | Lệnh gia hạn không tới được Redis, lock hết hạn. **Thread nghiệp vụ không bị dừng**, vẫn chạy và ghi tiếp |
| Redis failover (nguyên nhân 2 ở mục 2.6)      | Key lock mất trên master mới, watchdog gia hạn một key không còn tồn tại                                |
| Thread nghiệp vụ bị treo (deadlock, vòng lặp vô hạn) | Watchdog vẫn gia hạn đều đặn, **lock bị giữ mãi**. Đây là lỗi liveness ngược lại                 |
| Không có fencing token                         | Như nguyên nhân 1 ở mục 2.6                                                                             |

Kịch bản network partition, nguy hiểm nhất vì không cần GC pause:

```mermaid
sequenceDiagram
  participant W as Thread nghiệp vụ (A)
  participant D as Watchdog (A)
  participant R as Redis
  participant B as Client B
  participant S as DB
  D ->> R: lock() OK, TTL 30s
  Note over D,R: ✂️ network partition A ↔ Redis
  D -x R: gia hạn (thất bại)
  D -x R: gia hạn (thất bại)
  Note over R: 30s, key hết hạn
  B ->> R: lock() OK
  B ->> S: write(x=2)
  W ->> S: write(x=1)
  Note over W: A vẫn kết nối được DB,<br/>không ai báo cho thread nghiệp vụ biết đã mất lock
  Note over S: ❌ cả hai cùng ghi
```

Gốc của vấn đề: gia hạn lock và làm việc là **hai luồng tách rời**. Gia hạn thất bại thì Redisson không dừng (và cũng không thể dừng an toàn) thread nghiệp vụ đang chạy dở.

#### Còn `RFencedLock` của Redisson?

Bản Redisson mới có `RFencedLock`, trả về token qua `lockAndGetToken()`. Tốt hơn lock thường vì DB có thể kiểm token, nhưng token được sinh **trên chính Redis**, nên sau failover vẫn có thể lùi lại (nguyên nhân 2 ở mục 2.6). Dùng được cho mục đích giảm rủi ro, không thay được token từ nguồn linearizable (mục [5](#5-nguồn-cấp-token)).

> **Kết luận:** watchdog sửa được lỗi "đặt TTL ngắn hơn thời gian chạy job". Nó không biến Redis lock thành lock an toàn. Cơ chế gia hạn của etcd (`KeepAlive`) hay ZooKeeper (session heartbeat) cũng có giới hạn y hệt khi client bị pause hoặc partition. Khác biệt là chúng có token để storage chặn.

### 2.8 Hai phía của cuộc tranh luận Redlock

Năm 2016, Martin Kleppmann viết *How to do distributed locking* chỉ ra các vấn đề ở mục 2.6. Antirez (tác giả Redis) phản hồi bằng bài *Is Redlock safe?*. Mục này tóm tắt đại ý hai phía để thấy chỗ hai bên **đồng ý** và chỗ **thực sự khác nhau**.

#### Các lập luận chính

| Chủ đề | Antirez (bảo vệ Redlock) | Kleppmann (phản biện) |
|---|---|---|
| **Fencing token** | Nếu storage đã kiểm tra được token, tức là đã có check-and-set, thì giá trị random của Redlock cũng dùng được: storage chỉ cho ghi nếu bản ghi đang thuộc về đúng giá trị random đó. Không nhất thiết phải là số tăng dần | Giá trị random **không có thứ tự**. Muốn CAS theo "chủ hiện tại" thì người giữ lock phải đăng ký mình vào storage trước, tức là storage đã tự làm lock, Redlock thừa. Số tăng dần cho phép storage từ chối request cũ **mà không cần biết** chủ hiện tại là ai |
| **Process pause sau khi lấy lock** | Vấn đề này xảy ra với **mọi** hệ thống lock, kể cả ZooKeeper, không riêng gì Redlock | Đúng, chính vì thế mới cần token. ZooKeeper cấp được token (`zxid`), Redlock thì không |
| **Delay khi đang lấy lock** | Redlock đo thời gian từ lúc bắt đầu tới lúc lấy xong đa số, trừ ra khỏi TTL. Delay trong lúc lấy lock bị phát hiện | Đồng ý phần này. Vấn đề nằm ở pause và delay **sau** khi đã lấy lock |
| **Đồng hồ nhảy** | Lỗi vận hành: cấu hình NTP chỉnh dần (slew) thay vì nhảy (step), không chỉnh giờ tay | An toàn của thuật toán không nên phụ thuộc vào kỷ luật vận hành. Hệ đồng thuận (Raft, ZAB) vẫn đúng khi đồng hồ sai |
| **Restart mất dữ liệu** | Delayed restart: node khởi động lại phải chờ hết TTL | Lại thêm một giả định về thời gian |

#### Hai bên đồng ý ở đâu

- Lock dùng để **tối ưu hiệu năng**: một Redis đơn là đủ.
- Lock dùng cho **tính đúng đắn**: phải có kiểm tra ở phía storage.
- Process pause sau khi lấy lock là vấn đề của **mọi** lock dựa trên lease.

#### Khác nhau thực sự ở đâu

Ở câu hỏi: **Redlock có chỗ đứng không?**

- Antirez: có. Redlock là lock tốt hơn Redis đơn, đủ an toàn nếu vận hành đúng (đồng hồ ổn, delayed restart).
- Kleppmann: không. Dùng để tối ưu thì Redlock quá nặng (5 node), Redis đơn là đủ. Dùng cho đúng đắn thì Redlock quá yếu (không token, dựa vào thời gian), nên dùng ZooKeeper/etcd hoặc kiểm tra ở storage.

> **Tài liệu này theo quan điểm của Kleppmann**, vì nó không đòi hỏi giả định nào về đồng hồ hay vận hành. Nhưng cả hai phía đều dẫn tới cùng một quy tắc thực hành: **phần an toàn đặt ở storage**.

### 2.9 Chọn TTL và cơ chế gia hạn

Áp dụng cho mọi lock dựa trên lease: Redis, etcd lease, ZooKeeper session, Kubernetes `Lease`.

#### TTL ngắn hay dài

| | TTL ngắn (vài giây) | TTL dài (vài phút) |
|---|---|---|
| Client chết thật | ✅ Người khác lấy lock nhanh | ❌ Phải chờ lâu, hệ thống đứng |
| GC pause, mạng chập chờn | ❌ Lock đổi chủ liên tục, hai người cùng chạy thường xuyên hơn | ✅ Ít bị mất lock oan |
| Tải lên lock service | ❌ Gia hạn dày | ✅ Thưa |

Không có giá trị nào vừa đúng. TTL chỉ đổi **tần suất** hai người cùng giữ lock chứ không loại bỏ được nó (mục [2.4](#24-vậy-có-khóa-phân-tán-đúng-không)).

#### Quy tắc thực hành

1. **TTL lớn hơn nhiều lần pause dài nhất đo được.** Đo p99.9 của GC pause và độ trễ mạng tới lock service thực tế, không đoán.
2. **Gia hạn ở khoảng 1/3 TTL.** Còn 2 lần thử lại trước khi hết hạn.
3. **Tính hạn lease ở phía client từ lúc *gửi* request lấy lock, không phải lúc nhận phản hồi.** Lock service bắt đầu đếm TTL ở đâu đó trong khoảng giữa hai thời điểm này, nên lấy mốc sớm hơn cho an toàn.
4. **Dùng đồng hồ đơn điệu** (`System.nanoTime()`, `CLOCK_MONOTONIC`) để tính hạn, không dùng giờ hệ thống.
5. **Tự dừng trước khi hết hạn**, có trừ một khoảng an toàn.
6. **Gia hạn thất bại thì dừng ngay**: rollback transaction, không retry nghiệp vụ, không ghi tiếp.
7. **Job dài thì chia nhỏ.** Mỗi đoạn ghi có điều kiện kèm token và lưu checkpoint, thay vì đặt một TTL khổng lồ cho cả job.

```java
Duration ttl = Duration.ofSeconds(30);
Duration safetyMargin = Duration.ofSeconds(5);

long start = System.nanoTime();                  // mốc lấy TRƯỚC khi gửi request
long token = lockClient.acquire("job:accrual", ttl);
long deadline = start + ttl.minus(safetyMargin).toNanos();

for (Batch batch : batches) {
  if (System.nanoTime() >= deadline) {           // giảm cửa sổ rủi ro, KHÔNG loại bỏ được (TOCTOU)
    return;                                      // dừng, để người lấy lock sau làm tiếp từ checkpoint
  }
  int updated = repo.processWithToken(batch, token); // storage vẫn kiểm token, đây mới là lớp an toàn
  if (updated == 0) {
    return;                                      // đã bị fence → step down
  }
}
```

Bước kiểm tra `deadline` chỉ làm **giảm** khả năng ghi khi đã mất lock: process có thể bị pause ngay sau dòng `if`. Lớp an toàn thật vẫn là `processWithToken` ở phía storage.

#### Ví dụ thực tế: Kubernetes leader election

client-go có ba tham số, giá trị thường dùng như sau:

| Tham số         | Giá trị | Ý nghĩa                                                                         |
|-----------------|---------|---------------------------------------------------------------------------------|
| `LeaseDuration` | 15s     | Ứng viên khác phải chờ chừng này kể từ lần gia hạn cuối mà nó quan sát được, rồi mới được giành lease |
| `RenewDeadline` | 10s     | Leader không gia hạn được trong chừng này thì **tự bỏ** vai trò leader          |
| `RetryPeriod`   | 2s      | Khoảng cách giữa các lần thử gia hạn hoặc giành lease                            |

`RenewDeadline < LeaseDuration`: leader cũ tự dừng **trước** khi người khác được phép lên, chừa 5s làm khoảng an toàn. Đây đúng là quy tắc 5 ở trên. Dù vậy, như mục [9.7](#97-kubernetes-leader-election) đã nói, client-go **không** fence tài nguyên, nên một leader bị pause vẫn có thể ghi sau khi đã mất quyền.

---

## 3. Hai nhóm giải pháp: fence tài nguyên và fence node

|            | **Fence tài nguyên** (fencing token, epoch)                            | **Fence node** (STONITH: *Shoot The Other Node In The Head*)                                             |
|------------|------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------|
| Cách làm   | Tài nguyên từ chối mọi request mang token cũ                           | Cắt hẳn leader cũ: tắt nguồn qua IPMI, gỡ khỏi SAN, revoke quyền ghi, kill VM                            |
| Ví dụ      | Raft term, Kafka epoch, ES primary term, DB `max_token`                | Pacemaker/Corosync, HDFS HA (`sshfence`, script), cloud API detach disk                                  |
| Ưu điểm    | Không cần quyền điều khiển hạ tầng, đúng cả với message trễ trong mạng | Dùng được khi tài nguyên không hỗ trợ ghi có điều kiện (ổ đĩa chia sẻ, thiết bị cũ)                      |
| Nhược điểm | **Mọi** tài nguyên đều phải kiểm token                                 | Phải chắc chắn lệnh fence thành công trước khi leader mới chạy. Fence thất bại thì phải dừng chuyển giao |

Hai cách thường được **kết hợp**. Ví dụ HDFS HA dùng epoch ở JournalNode (fence tài nguyên), và trước đây còn dùng thêm `sshfence` để chặn NameNode cũ (fence node).

Phần còn lại của tài liệu tập trung vào **fence tài nguyên**, vì đây là cách tổng quát và đúng với cả mạng bất đồng bộ.

---

## 4. Fencing token: định nghĩa và điều kiện

### 4.1 Định nghĩa

Mỗi lần cấp lock hoặc bầu leader, coordinator trả kèm một **số tăng đơn điệu nghiêm ngặt**. Tùy hệ thống, số này được gọi là token, epoch, term, generation, ballot hay sequencer.

- Mọi request tác động lên tài nguyên đều mang token này.
- Tài nguyên ghi nhớ `maxToken`, tức token lớn nhất từng chấp nhận.
- Request có `token < maxToken` bị **từ chối**.
- Request có `token > maxToken` được chấp nhận, và `maxToken` được nâng lên.

```mermaid
sequenceDiagram
  participant A as Client A
  participant L as Lock service
  participant B as Client B
  participant S as Storage (maxToken)
  A ->> L: acquire
  L -->> A: OK, token=33
  Note over A: GC pause
  B ->> L: acquire
  L -->> B: OK, token=34
  B ->> S: write(x=2, token=34)
  Note over S: 34 ≥ 0 → nhận, maxToken=34
  A ->> S: write(x=1, token=33)
  Note over S: 33 < 34 → ❌ REJECT
  S -->> A: FENCED
  Note over A: step down
```

### 4.2 Ba điều kiện bắt buộc

| #     | Điều kiện                                                                                         | Hậu quả nếu vi phạm                                                        |
|-------|---------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------|
| **1** | Token **tăng đơn điệu nghiêm ngặt** và do **một nguồn linearizable** cấp                          | Hai leader nhận cùng token, hoặc token lùi lại sau khi coordinator restart |
| **2** | **Tài nguyên tự kiểm tra** token. Client không được tự kiểm rồi mới quyết định ghi                | Client bị pause thì bước tự kiểm trở nên vô nghĩa (TOCTOU)                 |
| **3** | Kiểm token, ghi dữ liệu và nâng `maxToken` là **một thao tác nguyên tử** trên **cùng tài nguyên** | Hai request xen nhau giữa check và write, cả hai cùng lọt                  |

Điều kiện 3 là chỗ hay bị làm sai nhất, xem mục [6](#6-kiểm-tra-token-ở-tầng-lưu-trữ) và [10](#10-anti-pattern-thường-gặp).

### 4.3 Phạm vi của `maxToken`

Khi thiết kế, cần chọn `maxToken` lưu ở cấp nào:

| Phạm vi                | Ví dụ                                        | Khi nào dùng                                                      |
|------------------------|----------------------------------------------|-------------------------------------------------------------------|
| Cả tài nguyên          | Một `maxToken` cho cả partition hoặc cả bảng | Leader quản toàn bộ tài nguyên, như Raft hay Kafka partition      |
| Từng bản ghi           | Cột `fencing_token` trên từng dòng           | Nhiều leader, mỗi leader quản một nhóm key, hoặc lock cấp bản ghi |
| Từng shard hoặc tenant | Bảng `shard_owner(shard_id, epoch)`          | Worker xử lý theo shard                                           |

Phạm vi phải **khớp với phạm vi của lock**. Lock theo shard mà `maxToken` lại theo từng dòng thì leader cũ vẫn ghi được vào những dòng leader mới chưa chạm tới.

### 4.4 `<` hay `<=`

- `token >= maxToken`: cùng một leader được ghi nhiều lần. Đây là trường hợp phổ biến.
- `token > maxToken`: mỗi token chỉ được ghi một lần. Dùng khi mỗi lần ghi phải đi kèm một lần cấp token mới.

### 4.5 Ghi muộn lọt qua trước khi token mới tới storage

Fencing token chỉ đảm bảo: **sau khi storage đã thấy token N thì không nhận token nhỏ hơn N nữa**. Nó **không** đảm bảo "chỉ người đang giữ lock mới được ghi". Storage chỉ biết token mà nó đã thấy, không biết token mà lock service vừa cấp.

```mermaid
sequenceDiagram
  participant A as Client A
  participant L as Lock service
  participant B as Client B
  participant S as Storage (maxToken)
  A ->> L: acquire
  L -->> A: OK, token=1
  Note over A: GC pause, lock hết hạn
  B ->> L: acquire
  L -->> B: OK, token=2
  B ->> S: read x (thấy x=0)
  A ->> S: write(x=1, token=1)
  Note over S: 1 ≥ 0 → nhận, maxToken=1
  B ->> S: write(x=f(0), token=2)
  Note over S: 2 ≥ 1 → nhận, maxToken=2
  Note over S: thay đổi của A bị ghi đè mất (lost update)
```

Lúc A ghi, storage chưa từng thấy token 2 nên không có căn cứ gì để từ chối.

#### Khi nào đây là lỗi thật

| Thao tác của B                                                     | Kết quả                                                                                                                       |
|--------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------|
| Ghi đè thuần, giá trị không phụ thuộc dữ liệu đã đọc (`SET x = 5`) | **Đúng.** Hai lần ghi được xếp thứ tự A(1) rồi B(2), tương đương A làm xong rồi B mới lấy lock                                |
| Đọc, sửa rồi ghi, và B đọc **trước** khi A ghi                     | **Lost update.** B ghi đè thay đổi của A dựa trên dữ liệu đã cũ                                                               |
| Không idempotent (append, increment, gửi thông báo)                | **Trùng lặp.** Cả hai lần đều được áp dụng                                                                                    |

Lỗi thật nằm ở chỗ **B đọc dữ liệu cũ**, không phải ở việc storage nhận token 1.

#### Cách xử lý

1. **Đăng ký token ngay khi lấy lock, trước khi đọc.** Việc đầu tiên B làm là nâng `maxToken`:

   ```sql
   UPDATE resource
   SET max_token = :token
   WHERE id = :id
     AND max_token < :token; -- 0 dòng → token đã cũ, step down
   ```

   Sau bước này, lần ghi bằng token 1 của A bị từ chối. Nếu A kịp ghi *trước* bước đăng ký thì B đọc *sau* lần ghi đó, nên B vẫn thấy dữ liệu mới nhất. Mục [8.2](#82-quy-trình-chuẩn-khi-lên-làm-leader) áp dụng đúng nguyên tắc này: leader mới fence trước rồi mới đọc trạng thái.

2. **Kết hợp token với version (CAS).** Lần ghi mang theo version đã đọc:

   ```sql
   UPDATE resource
   SET data      = :data,
       version   = version + 1,
       max_token = :token
   WHERE id = :id
     AND version = :expectedVersion
     AND max_token <= :token; -- A ghi xen vào → version đã đổi → 0 dòng → đọc lại
   ```

   Cách này chặn lost update kể cả khi không có bước đăng ký. Xem thêm mục [6.4](#64-optimistic-locking-theo-version-biến-thể-không-cần-lock-service).

3. **Đưa cả thao tác đọc, sửa, ghi vào storage cho nguyên tử**, bằng một câu lệnh (`SET balance = balance - :amount`) hoặc một transaction (mục [6.2](#62-sql-select--for-update)). Khi đó lock chỉ còn tác dụng giảm xung đột.

4. **Thao tác không idempotent** thì dùng idempotency key hoặc unique constraint, ví dụ `(resource_id, operation_id)`. Xem mục [7.2](#72-các-cách-xử-lý).

> Kết luận: fencing token **không phải** mutual exclusion. Nó chỉ chặn được những lần ghi muộn *sau khi* storage đã biết token mới hơn. Muốn tránh lost update thì storage phải tham gia vào việc kiểm soát, bằng một trong các cách trên.

---

## 5. Nguồn cấp token

### 5.1 Bảng tổng hợp

| Hệ thống           | Token                                                                   | Ghi chú                                                                          |
|--------------------|-------------------------------------------------------------------------|----------------------------------------------------------------------------------|
| ZooKeeper          | `czxid` (zxid lúc tạo znode khóa) hoặc `version` / `cversion` của znode | zxid tăng toàn cục và tồn tại qua restart                                        |
| etcd               | `revision`: `create_revision` hoặc `mod_revision` của key khóa          | Revision tăng toàn cục trên cả cluster                                           |
| Consul             | `LockIndex` hoặc `ModifyIndex` của session/KV                           |                                                                                  |
| Raft (tự cài)      | `currentTerm`                                                           | Phải được lưu bền vững (persist) trước khi trả lời RPC                           |
| Paxos              | ballot number `(round, nodeId)`                                         | Ghép nodeId để không trùng                                                       |
| Kafka              | leader epoch, controller epoch, producer epoch, consumer generation     | Xem mục [9.3](#93-kafka)                                                         |
| RDBMS              | `UPDATE lock SET epoch = epoch + 1 ... RETURNING epoch` hoặc sequence   | Linearizable trên một primary. Cẩn thận khi failover với async replica           |
| Kubernetes `Lease` | `leaseTransitions`, `resourceVersion`                                   | Bản thân client-go leader election **không** fence tài nguyên. Phải tự gắn token |

### 5.2 Nguồn **không** dùng được

| Nguồn                                    | Lý do                                                                                                 |
|------------------------------------------|-------------------------------------------------------------------------------------------------------|
| Timestamp (`System.currentTimeMillis()`) | Đồng hồ lệch hoặc lùi, hai node có thể sinh ra cùng giá trị                                           |
| UUID ngẫu nhiên                          | Không so sánh lớn nhỏ được                                                                            |
| Redis `SET key val NX PX`                | Không có số tăng đơn điệu. Failover sang replica async có thể làm mất lock                            |
| Redlock                                  | Không cung cấp fencing token, đồng thời phụ thuộc vào giả định đồng hồ (theo phản biện của Kleppmann) |
| Bộ đếm in-memory trên một node           | Mất khi restart, token có thể lùi                                                                     |

> Nếu buộc phải dùng Redis làm lock, hãy coi nó chỉ là tối ưu hiệu năng (để giảm làm trùng) chứ không phải cơ chế an toàn. Phần an toàn phải nằm ở storage, ví dụ optimistic locking theo version. Phân tích chi tiết ở mục [2.6](#26-vì-sao-redis-lock-và-redlock-không-an-toàn).

### 5.3 Lấy token từ etcd (Go)

```go
sess, _ := concurrency.NewSession(cli, concurrency.WithTTL(10))
election := concurrency.NewElection(sess, "/election/job-42")

if err := election.Campaign(ctx, nodeID); err != nil { /* ... */ }

// Revision của key leader chính là fencing token: tăng toàn cục, duy nhất
token := election.Rev()

// Ghi có điều kiện ngay trong etcd: chỉ thành công nếu mình vẫn là leader
leaderKey := election.Key()
resp, _ := cli.Txn(ctx).
    If(clientv3.Compare(clientv3.CreateRevision(leaderKey), "=", token)).
    Then(clientv3.OpPut("/data/job-42", payload)).
    Commit()
if !resp.Succeeded {
    stepDown()
}
```

Với tài nguyên nằm **ngoài** etcd, cần gửi `token` kèm request để tài nguyên đó tự kiểm tra.

### 5.4 Lấy token từ ZooKeeper (Curator, Java)

```java
// Tạo ephemeral sequential znode; czxid là fencing token
String path = client.create()
    .withMode(CreateMode.EPHEMERAL_SEQUENTIAL)
    .forPath("/locks/job-42/lock-");

// ... chờ tới khi znode của mình nhỏ nhất (theo recipe lock chuẩn) ...

Stat stat = client.checkExists().forPath(path);
long token = stat.getCzxid();   // zxid tăng toàn cục
```

> ⚠️ Trên ZooKeeper, **ghi** là linearizable nhưng **đọc** từ follower có thể là giá trị cũ. Trước một lần đọc cần giá trị mới nhất, phải gọi `sync()`.

### 5.5 Lấy token từ chính DB

```sql
CREATE TABLE leader_lease
(
  name       TEXT PRIMARY KEY,
  holder     TEXT,
  epoch      BIGINT NOT NULL DEFAULT 0,
  expires_at TIMESTAMPTZ
);

-- Xin quyền: chỉ thành công nếu lease trống hoặc đã hết hạn; epoch tăng mỗi lần chuyển chủ
UPDATE leader_lease
SET holder     = :me,
    epoch      = epoch + 1,
    expires_at = now() + interval '10 seconds'
WHERE name = 'job-42'
  AND (holder IS NULL
   OR expires_at
    < now())
  RETURNING epoch; -- giá trị trả về là fencing token
```

Cách này dùng đồng hồ của **DB** làm chuẩn, nên tránh được lệch đồng hồ giữa các client. Nó vẫn cần storage kiểm token như ở mục 6.

---

## 6. Kiểm tra token ở tầng lưu trữ

### 6.1 SQL: check và ghi trong một câu lệnh (khuyên dùng)

```sql
UPDATE resource
SET data      = :data,
    max_token = :token
WHERE id = :id
  AND max_token <= :token; -- leader cũ (token nhỏ hơn) sẽ update 0 dòng
```

- Kết quả **1 dòng**: ghi thành công.
- Kết quả **0 dòng**: hoặc đã bị fence, hoặc bản ghi không tồn tại. Cần phân biệt hai trường hợp nếu cần, và nếu bị fence thì phải **step down** ngay.

Câu lệnh này nguyên tử nhờ row lock ngầm của `UPDATE`, nên không cần transaction tường minh.

### 6.2 SQL: `SELECT ... FOR UPDATE`

```sql
BEGIN;
SELECT max_token
FROM resource
WHERE id = :id FOR UPDATE;
-- ứng dụng: nếu max_token > :token thì ROLLBACK và step down
UPDATE resource
SET data      = :data,
    max_token = :token
WHERE id = :id;
-- các ghi khác thuộc cùng thao tác nghiệp vụ, CÙNG transaction
COMMIT;
```

Cách này đúng vì **check và write nằm trong cùng một transaction, trên dòng đã bị khóa**. Dùng khi một thao tác nghiệp vụ phải ghi nhiều bảng.

### 6.3 Fence một tập bản ghi theo shard

Khi mỗi leader quản một shard và phải ghi vào nhiều bảng:

```sql
BEGIN;
-- 1. khóa dòng fence của shard, đồng thời nâng epoch
UPDATE shard_fence
SET epoch = :token
WHERE shard_id = :shard
  AND epoch <= :token;
-- 0 dòng → ROLLBACK, step down

-- 2. mọi ghi nghiệp vụ của shard trong CÙNG transaction
INSERT INTO orders (...)
VALUES (...);
UPDATE inventory
SET...WHERE shard_id = :shard AND...;
COMMIT;
```

Mẫu này hoạt động vì mọi transaction ghi vào shard đều phải đi qua dòng `shard_fence`, nên chúng bị **tuần tự hóa** tại đó. Ghi nào bỏ qua bước 1 thì không được fence.

### 6.4 Optimistic locking theo version: biến thể không cần lock service

```sql
UPDATE resource
SET data    = :data,
    version = version + 1
WHERE id = :id
  AND version = :expectedVersion;
```

Optimistic locking không phải fencing token, nhưng đảm bảo một tính chất tương tự ở cấp từng bản ghi: không ai ghi đè được thay đổi mà mình chưa đọc. Nếu mọi thao tác đều theo dạng đọc, sửa rồi ghi với CAS, có khi không cần lock nữa. Lock chỉ còn tác dụng giảm xung đột.

### 6.5 Hỗ trợ ghi có điều kiện ở các storage khác

| Storage             | Cơ chế                                                                                            |
|---------------------|---------------------------------------------------------------------------------------------------|
| PostgreSQL / MySQL  | `UPDATE ... WHERE token <= :t`, `SELECT FOR UPDATE`                                               |
| etcd                | `Txn().If(Compare(...)).Then(...)`                                                                |
| ZooKeeper           | `setData(path, data, expectedVersion)`, `multi()`                                                 |
| DynamoDB            | `ConditionExpression: max_token <= :t`                                                            |
| S3                  | Conditional write: `If-Match` (ETag), `If-None-Match`                                             |
| Elasticsearch       | `if_seq_no` + `if_primary_term`                                                                   |
| Cassandra           | Lightweight transaction `UPDATE ... IF max_token <= ?` (Paxos, chậm)                              |
| Kafka (producer)    | Producer epoch qua `transactional.id`, xem mục [9.3.5](#935-producer-epoch-fence-zombie-producer) |
| File trên đĩa chung | Không có sẵn. Cần STONITH hoặc lock cấp storage (SCSI-3 persistent reservation)                   |

---

## 7. Side effect ra ngoài storage

Đây là nơi phần lớn hệ thống "có dùng fencing" vẫn hỏng.

### 7.1 Ví dụ sai

```java
long token = lock.acquire();
db.

checkToken(token);                   // ✅ token hợp lệ (transaction 1, đã commit)
s3.

putObject("report.pdf",bytes);      // ❌ S3 không biết token là gì
emailService.

send(customer, "Đã xong"); // ❌ email không thu hồi được
```

Nếu A bị pause sau dòng `checkToken`, A vẫn ghi S3 và gửi email sau khi B đã lên làm leader.

### 7.2 Các cách xử lý

**a) Đưa side effect vào storage có fencing (outbox pattern)**

```sql
BEGIN;
UPDATE shard_fence
SET epoch = :token
WHERE shard_id = :s
  AND epoch <= :token; -- fence
INSERT INTO outbox (id, kind, payload, created_by_token)
VALUES (:uuid, 'SEND_EMAIL', :json, :token);
COMMIT;
```

Một relay worker đọc bảng `outbox` rồi thực hiện side effect. Worker này phải **idempotent** (theo `outbox.id`), vì nó có thể gửi lại sau khi crash.

**b) Ghi có điều kiện ở chính tài nguyên ngoài**

S3 dùng `If-Match` hoặc `If-None-Match`, Elasticsearch dùng `if_primary_term`. Hoặc gửi kèm token sang service bên kia để service đó tự lưu `maxToken`.

**c) Idempotency key cho side effect không đảo ngược được**

Với thanh toán, gửi email hay gọi API đối tác: gửi kèm một `Idempotency-Key` tất định. Ví dụ `hash(orderId, step)`, **không** dùng token, vì leader mới làm lại cùng bước đó phải sinh ra cùng key. Phía nhận tự loại bỏ bản trùng.

**d) Thiết kế để kết quả không phụ thuộc ai ghi cuối**

Ghi dữ liệu dưới dạng kết quả tất định từ input (ví dụ `report-{orderId}-{version}.pdf`), để A và B ghi cùng nội dung. Khi đó ghi trùng vô hại.

### 7.3 Bảng quyết định

| Side effect                         | Cách xử lý                                          |
|-------------------------------------|-----------------------------------------------------|
| Ghi DB chính                        | Fencing token trong cùng transaction (mục 6)        |
| Ghi storage có hỗ trợ CAS           | Ghi có điều kiện kèm token hoặc version             |
| Ghi storage không có CAS            | Outbox kèm relay idempotent, hoặc tên file tất định |
| Gọi service nội bộ                  | Truyền token, service kia tự fence                  |
| Gọi bên thứ ba, gửi tiền, gửi email | Outbox kèm idempotency key                          |

---

## 8. Leader mới phải khôi phục

Fencing token chỉ đảm bảo **leader cũ không ghi được nữa**. Nó **không** xử lý phần việc dở dang leader cũ để lại.

### 8.1 Dữ liệu dở dang trông như thế nào

| Tình huống                           | Ví dụ                                                           |
|--------------------------------------|-----------------------------------------------------------------|
| Quy trình nhiều bước dừng giữa chừng | A làm xong 3 trong 5 bước của một saga                          |
| Ghi chưa đủ quorum                   | A ghi entry lên 1 trong 3 replica rồi chết                      |
| Đã ghi nhưng client chưa nhận ack    | Client không biết thao tác thành công hay thất bại, và sẽ retry |
| Client đã nhận ack                   | Dữ liệu **bắt buộc** phải còn                                   |
| Outbox còn bản ghi chưa gửi          | Email hoặc thanh toán đang chờ relay                            |

### 8.2 Quy trình chuẩn khi lên làm leader

```mermaid
flowchart TD
  A[Nhận epoch E mới từ coordinator] --> B[FENCE: thiết lập E tại mọi tài nguyên/replica]
  B --> C{Có tài nguyên/quorum nào chưa xác nhận E?}
  C -- chưa đủ --> B
  C -- đủ --> D[XÁC ĐỊNH trạng thái đã commit]
  D --> E[HOÀN TẤT hoặc HỦY phần dở dang, mọi thao tác mang epoch E]
  E --> F[Mở nhận yêu cầu ghi mới]
  B -. thấy epoch > E .-> X[Step down]
  D -. thấy epoch > E .-> X
  E -. thấy epoch > E .-> X
```

**Bước 1. Nhận epoch.** Epoch do nguồn linearizable cấp và lớn hơn mọi epoch trước đó.

**Bước 2. Fence.** Thiết lập `maxToken = E` tại các tài nguyên hoặc replica cần thiết.

- Với hệ dựa trên quorum (Raft, Paxos, HDFS QJM) thì cần **đa số** xác nhận.
- Với hệ chỉ có một tài nguyên (một DB) thì một lần ghi có điều kiện là đủ.
- Từ lúc này, mọi thao tác của leader cũ đều bị từ chối, nên trạng thái **không còn thay đổi phía sau lưng leader mới**.

**Bước 3. Xác định phần đã commit.** Phải trả lời được câu hỏi: thao tác nào chắc chắn đã được xác nhận cho client?

- Raft: entry đã commit chắc chắn nằm trên leader mới, nhờ quy tắc chỉ bầu node có log đủ mới (election restriction).
- Paxos: giá trị có ballot cao nhất trong các phản hồi Promise.
- Saga hoặc job: đọc bảng trạng thái và outbox.

**Bước 4. Hoàn tất hoặc hủy phần dở dang (roll forward hoặc roll back).**

- Phần đã commit: giữ nguyên, và nếu cần thì làm tiếp cho xong (roll forward).
- Phần chưa commit và client chưa nhận ack: được phép bỏ hoặc ghi đè.
- Phần không xác định được: chọn quy tắc tất định, và mọi leader mới đều phải ra cùng một quyết định.

**Bước 5. Nhận ghi mới.** Chỉ khi 4 bước trên xong.

### 8.3 Leader chồng leader

Trong lúc B đang khôi phục, C có thể lên làm leader với epoch lớn hơn. Vì vậy:

- **Mọi thao tác khôi phục của B đều mang epoch của B**, để C fence được chúng.
- **Khôi phục phải idempotent**, vì C có thể làm lại đúng những bước B đã làm dở.
- **Không có bước nào "đã xác nhận rồi thì thôi"**. Mỗi lần ghi đều phải được storage kiểm tra lại token.
- Thấy epoch lớn hơn ở bất kỳ phản hồi nào thì **step down ngay**.

### 8.4 Thông tin luôn có thể đã cũ

- Epoch mà một node đang giữ trong bộ nhớ có thể đã lỗi thời.
- Giá trị đọc từ cache, read replica hay follower ZooKeeper có thể đã lỗi thời.
- Chỉ coordinator (nguồn linearizable) quyết định epoch hiện tại. Mọi bên khác chỉ cần tuân theo quy tắc **từ chối số nhỏ hơn số lớn nhất đã thấy**.

Hệ quả là thuật toán **không được giả định có ai biết trạng thái toàn cục**. Mỗi bên chỉ hành động dựa trên những gì nó đã quan sát được, và các quy tắc phải đủ để kết quả vẫn đúng.

### 8.5 Không ghi đè mù quáng

"Leader mới ghi đè toàn bộ dữ liệu của leader cũ" chỉ an toàn khi phần bị ghi đè **chưa được xác nhận** cho bất kỳ client nào. Raft chỉ ghi đè **phần chưa commit** của follower. Kafka truncate follower về **điểm khớp với log của leader mới**. Không hệ thống nào xóa dữ liệu đã commit.

---

## 9. Đối chiếu với các hệ thống thực tế

### 9.1 Raft: `term`

**Quy tắc cơ bản**

- Mỗi lần bầu cử tăng `currentTerm`. `currentTerm` và `votedFor` phải được lưu bền vững trước khi trả lời.
- RPC mang term nhỏ hơn `currentTerm` bị từ chối.
- Node thấy term lớn hơn thì cập nhật term và **tự hạ xuống làm follower**.
- Mỗi entry trong log mang term của leader đã tạo ra nó.

**Election restriction:** node chỉ bỏ phiếu cho ứng viên có log **ít nhất mới bằng mình**. Log được so sánh theo term của entry cuối, sau đó tới độ dài. Nhờ vậy leader mới chắc chắn có đủ mọi entry đã commit.

**Bước khôi phục: tình huống Figure 8**

Cluster 5 node S1 tới S5:

| Bước | Sự kiện                                                                                                                                                                                                                                         |
|------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| a    | S1 là leader term 2, ghi entry `(idx=2, term=2)` lên S1 và S2 rồi crash                                                                                                                                                                         |
| b    | S5 được bầu ở term 3 (phiếu từ S3, S4, S5), ghi `(idx=2, term=3)` lên chính nó rồi crash                                                                                                                                                        |
| c    | S1 restart, được bầu ở term 4, sao chép `(idx=2, term=2)` lên S3. Lúc này entry đã có trên S1, S2, S3, tức **đa số**                                                                                                                            |
| d    | Nếu S1 coi entry đó **đã commit** chỉ vì đã đủ đa số, rồi crash, thì S5 vẫn có thể được bầu ở term 5 (phiếu từ S2, S3, S4, vì log của S5 có entry cuối term 3 > 2) và **ghi đè** `idx=2` bằng entry của nó. Kết quả là entry "đã commit" bị mất |

**Quy tắc khắc phục:** leader chỉ commit **bằng cách đếm replica** đối với entry **thuộc term của chính nó**. Các entry của term cũ chỉ được commit **gián tiếp**, khi một entry của term hiện tại phía sau chúng được commit. Vì vậy leader mới thường ghi ngay một **no-op entry** đầu term.

Đây chính là bước 3 và 4 của quy trình ở mục 8: leader mới không vội tin dữ liệu của leader cũ là đã commit, mà xác nhận lại bằng epoch của chính mình.

**Read:** leader muốn trả lời read linearizable phải xác nhận mình vẫn là leader, bằng `ReadIndex` (heartbeat tới đa số) hoặc bằng **lease read** (giả định đồng hồ bị chặn lệch). Đây lại là bài toán lease ở mục 2.2.

### 9.2 Paxos: `ballot number`

| Phase                       | Ý nghĩa với fencing                                                                                                                                              |
|-----------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **1a Prepare(b)**           | Proposer xin quyền với ballot `b`                                                                                                                                |
| **1b Promise(b, accepted)** | Acceptor **hứa** từ chối mọi ballot `< b` (đây là bước **fence**), đồng thời trả về giá trị đã accept với ballot cao nhất                                        |
| **2a Accept(b, v)**         | Nếu có acceptor trả về giá trị đã accept, proposer **bắt buộc** chọn `v` là giá trị có ballot cao nhất trong số đó (đây là bước **tôn trọng dữ liệu leader cũ**) |
| **2b Accepted**             | Acceptor chỉ nhận nếu chưa hứa với ballot nào lớn hơn `b`                                                                                                        |

Multi-Paxos chạy Phase 1 một lần cho cả dãy slot rồi chỉ chạy Phase 2 cho mỗi giá trị, tương tự leader Raft giữ nguyên term.

### 9.3 Kafka

Kafka có **nhiều tầng epoch**, mỗi tầng fence một loại "zombie" khác nhau.

| Epoch                                                 | Fence ai                                        |
|-------------------------------------------------------|-------------------------------------------------|
| Controller epoch                                      | Controller cũ (trước KRaft)                     |
| Leader epoch (theo partition)                         | Leader cũ của partition và follower có log lệch |
| Partition epoch / ZK version của trạng thái partition | Cập nhật ISR từ leader cũ                       |
| Producer epoch (theo `transactional.id`)              | Producer cũ (zombie) cùng `transactional.id`    |
| Consumer group generation                             | Consumer cũ commit offset sau khi đã rebalance  |
| Broker epoch                                          | Broker restart nhưng gửi request từ phiên trước |

#### 9.3.1 Các khái niệm

- **LEO (Log End Offset):** offset kế tiếp sẽ ghi trên một replica.
- **HW (High Watermark):** offset lớn nhất mà **mọi replica trong ISR** đã có. Consumer chỉ đọc được dữ liệu dưới HW.
- **ISR (In-Sync Replicas):** các replica theo kịp leader.
- **acks=all:** producer chỉ nhận ack khi mọi replica trong ISR đã có message (kết hợp với `min.insync.replicas`).

#### 9.3.2 Luồng chuyển leader

| Bước | Ai làm                                      | Nội dung                                                                                                |
|------|---------------------------------------------|---------------------------------------------------------------------------------------------------------|
| 1    | **Controller** (ZooKeeper-based hoặc KRaft) | Phát hiện leader chết, chọn leader mới **trong ISR**, tăng leader epoch                                 |
| 2    | Controller                                  | Phát metadata hoặc `LeaderAndIsr` xuống các broker                                                      |
| 3    | Leader mới                                  | Nhận vai trò và **nhận ghi ngay**. Không chờ gom dữ liệu từ broker khác, vì log của leader mới là chuẩn |
| 4    | Follower                                    | Hỏi leader `OffsetsForLeaderEpoch`: "epoch E của tôi kết thúc ở offset nào trên log của anh?"           |
| 5    | Follower                                    | **Truncate** phần log vượt quá offset đó, rồi **fetch** (kéo) tiếp từ leader                            |

Điểm then chốt: replicate trong Kafka là **follower kéo về**, không phải leader đẩy đi. Leader mới cũng **không** đi gom message từ các broker khác về.

#### 9.3.3 Vì sao cần leader epoch (KIP-101)

Trước KIP-101, follower truncate dựa trên **HW**. Có hai lỗi:

**Kịch bản 1: mất dữ liệu đã commit**

| Bước | A (leader)           | B (follower)                                                       |
|------|----------------------|--------------------------------------------------------------------|
| 1    | log `[m0, m1]`, HW=2 | log `[m0, m1]`, HW=1 (HW của follower cập nhật trễ một nhịp fetch) |
| 2    |                      | B restart, truncate về HW=1, log còn `[m0]`                        |
| 3    | A chết               | B lên làm leader                                                   |
| 4    |                      | `m1` **mất**, dù đã được ack cho producer                          |

**Kịch bản 2: log lệch nhau (divergence)**

Hai replica cùng crash rồi restart. Mỗi replica giữ một message khác nhau tại cùng một offset, và từ đó hai log lệch nhau vĩnh viễn.

**Giải pháp:** mỗi record batch mang `partitionLeaderEpoch`, và mỗi replica giữ một **leader epoch cache** dạng `epoch → start offset`. Khi restart, follower **không** truncate theo HW của mình nữa mà hỏi leader hiện tại `OffsetsForLeaderEpoch`, rồi truncate đúng tới điểm lệch. KIP-279 sửa thêm trường hợp leader đổi nhanh liên tiếp.

#### 9.3.4 Leader cũ còn sống

| Cấu hình                               | Điều gì xảy ra                                                                                                                                                                                                                                                                                                                  |
|----------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `acks=all`, `min.insync.replicas >= 2` | Leader cũ có thể nhận ghi, nhưng không follower nào fetch từ nó nữa nên HW không tăng và producer không nhận được ack. Leader cũ cũng không tự thu ISR về một mình nó được, vì việc thay đổi ISR là cập nhật có điều kiện theo ZK version hoặc partition epoch. Producer nhận lỗi `NOT_LEADER_OR_FOLLOWER` rồi refresh metadata |
| `acks=1`                               | Leader cũ ack ngay. Các message đó **sẽ mất** khi leader cũ quay về làm follower và bị truncate                                                                                                                                                                                                                                 |
| `unclean.leader.election.enable=true`  | Replica ngoài ISR có thể lên leader, và dữ liệu đã commit có thể mất. Đây là đánh đổi chủ động để ưu tiên availability                                                                                                                                                                                                          |

KIP-320 bổ sung leader epoch vào fetch request của client, để consumer phát hiện được truncation và leader đã cũ.

#### 9.3.5 Producer epoch: fence zombie producer

Đây là dạng fencing token gần nhất với bài toán "job chạy trùng" ở tầng ứng dụng:

1. Producer gọi `initTransactions()` với `transactional.id = "orders-processor-1"`.
2. Transaction coordinator **tăng producer epoch** cho id đó, đồng thời abort hoặc hoàn tất transaction dở dang của epoch cũ. Đây là bước khôi phục.
3. Instance cũ (zombie) cùng id gửi request với epoch cũ và nhận `ProducerFencedException`.

Kết hợp với `sendOffsetsToTransaction`, Kafka cho phép xử lý **exactly-once** theo mô hình đọc, xử lý, ghi ngay cả khi có zombie.

#### 9.3.6 Consumer generation

Mỗi lần rebalance, group coordinator tăng **generation id**. Consumer commit offset kèm generation cũ thì bị từ chối (`ILLEGAL_GENERATION`), nên consumer cũ không ghi đè được offset của consumer mới.

#### 9.3.7 KRaft

KIP-500 thay ZooKeeper bằng một **Raft quorum** nội bộ để lưu metadata. Controller epoch giờ chính là term của Raft. Từ Kafka 4.0 không còn chế độ ZooKeeper.

### 9.4 HDFS NameNode HA (Quorum Journal Manager)

- NameNode active ghi edit log lên một nhóm **JournalNode** (thường là 3 hoặc 5).
- Khi failover, NameNode mới gửi `newEpoch(E)` tới các JournalNode. Mỗi JournalNode hứa từ chối writer có epoch `< E`. Cần **đa số** đồng ý, giống Phase 1 của Paxos.
- Tiếp theo là bước **recovery**: đồng bộ segment edit log cuối cùng giữa các JournalNode (lấy bản đã được đa số chấp nhận) rồi mới ghi tiếp.
- Ngoài ra còn có fence node (`sshfence` hoặc script) để chặn NameNode cũ tiếp tục phục vụ **read** cũ.

### 9.5 Google Chubby: sequencer

- Người giữ lock xin một **sequencer**, gồm tên lock, chế độ và **lock generation number**.
- Client gửi sequencer kèm request tới server tài nguyên. Server kiểm tra với Chubby (hoặc so với sequencer lớn nhất nó đã thấy) rồi từ chối sequencer cũ.
- Với server không hỗ trợ sequencer, Chubby có **lock-delay**: lock bị nhả do client chết thì phải chờ một khoảng (ví dụ 1 phút) mới được cấp lại. Đây là biện pháp giảm rủi ro chứ không đảm bảo an toàn.

### 9.6 Elasticsearch: `primary term`

- Mỗi lần shard đổi primary, `primary_term` tăng.
- Mọi thao tác mang `(primary_term, seq_no)`. Replica từ chối thao tác từ primary có term cũ.
- Client dùng `if_seq_no` và `if_primary_term` để ghi có điều kiện (optimistic concurrency).
- Primary mới làm **resync** với replica theo checkpoint, cắt bỏ thao tác chưa được xác nhận vượt quá global checkpoint.

### 9.7 Kubernetes leader election

- client-go `leaderelection` dùng đối tượng `Lease` cùng optimistic concurrency (`resourceVersion`).
- Tài liệu của client-go nói rõ cơ chế này **không đảm bảo** chỉ có một leader tại một thời điểm (do lệch đồng hồ và pause).
- Nếu workload ghi vào tài nguyên ngoài, phải tự gắn fencing token. Có thể dùng `leaseTransitions` hoặc một bộ đếm riêng tăng bằng CAS.

### 9.8 Fencing token khác quorum term ở chỗ nào

|             | Fencing token (lock service + tài nguyên)                          | Term / ballot / epoch (quorum)            |
|-------------|--------------------------------------------------------------------|-------------------------------------------|
| Ai thực thi | **Một tài nguyên** tự kiểm tra                                     | **Đa số node** cùng hứa                   |
| Bên thứ ba  | Cần coordinator cấp token, và storage phải hỗ trợ ghi có điều kiện | Không cần, tự đồng thuận                  |
| Chịu lỗi    | Phụ thuộc độ sẵn sàng của coordinator và tài nguyên                | Chịu được `f` node lỗi khi có `2f+1` node |
| Điểm yếu    | Tài nguyên không kiểm token thì cơ chế vô tác dụng                 | Cần đa số node còn sống và liên lạc được  |
| Ví dụ       | Chubby sequencer, DB `max_token`, S3 conditional write             | Raft, Paxos, HDFS QJM, ZAB                |

Hai cơ chế có chung bản chất: **số tăng đơn điệu, bên nhận từ chối mọi số nhỏ hơn số lớn nhất đã thấy, và người mới phải tiếp nhận lại trạng thái của người cũ trước khi làm việc mới.**

---

## 10. Anti-pattern thường gặp

| #  | Anti-pattern                                                    | Vì sao sai                                          | Cách đúng                                                                         |
|----|-----------------------------------------------------------------|-----------------------------------------------------|-----------------------------------------------------------------------------------|
| 1  | Client tự kiểm `lock.isHeld()` rồi mới ghi                      | TOCTOU, pause xen vào giữa                          | Storage kiểm token, check và ghi nguyên tử                                        |
| 2  | Dùng timestamp làm token                                        | Đồng hồ lệch hoặc lùi                               | Số tăng đơn điệu từ nguồn linearizable                                            |
| 3  | Kiểm token ở transaction này, ghi ở transaction khác            | Có khoảng hở giữa hai transaction                   | Cùng một transaction hoặc một câu lệnh                                            |
| 4  | Kiểm token ở DB nhưng ghi sang S3 hoặc gọi API                  | Tài nguyên thứ hai không biết token                 | Outbox, ghi có điều kiện, idempotency key                                         |
| 5  | Phạm vi `maxToken` không khớp phạm vi lock                      | Leader cũ ghi được vào chỗ leader mới chưa chạm tới | Fence theo đúng đơn vị lock (shard, tenant)                                       |
| 6  | Bị fence thì retry                                              | Leader cũ tiếp tục quấy rối, tốn tài nguyên         | Step down, dừng hẳn                                                               |
| 7  | Leader mới ghi đè toàn bộ                                       | Mất dữ liệu đã xác nhận                             | Chỉ ghi đè phần chưa commit                                                       |
| 8  | Leader mới tin dữ liệu cũ đã commit chỉ vì đã nằm trên đa số    | Lỗi Figure 8 của Raft                               | Commit lại bằng epoch của mình (no-op)                                            |
| 9  | Bước khôi phục không mang epoch                                 | Leader mới hơn không fence được                     | Mọi thao tác đều mang epoch                                                       |
| 10 | Khôi phục không idempotent                                      | Leader kế tiếp làm lại thì bị trùng                 | Thiết kế mọi bước có thể làm lại                                                  |
| 11 | Đọc epoch hoặc trạng thái từ cache hay replica rồi coi là chuẩn | Dữ liệu cũ                                          | Đọc linearizable (ZooKeeper `sync()`, etcd linearizable read) hoặc dựa vào reject |
| 12 | Dùng Redis/Redlock làm cơ chế an toàn                           | Không có token đơn điệu, phụ thuộc đồng hồ          | Coi Redis chỉ là tối ưu, an toàn nằm ở storage                                    |
| 13 | Lease timeout ngắn hơn GC pause thực tế                         | Lock đổi chủ liên tục                               | Đo pause thực tế, tách heartbeat khỏi thread bị pause                             |
| 14 | Lưu token trong bộ nhớ của coordinator tự cài                   | Restart thì token lùi                               | Lưu bền vững trước khi trả về                                                     |
| 15 | Chỉ kiểm token ở lần ghi cuối, sau khi đã đọc và tính toán xong | Leader cũ ghi xen trước khi token mới tới storage, gây lost update (mục [4.5](#45-ghi-muộn-lọt-qua-trước-khi-token-mới-tới-storage)) | Đăng ký token trước khi đọc, hoặc CAS theo version                                |
| 16 | Tin rằng watchdog/tự gia hạn lease thì không bao giờ mất lock | GC pause dừng cả timer gia hạn, partition làm gia hạn thất bại mà thread nghiệp vụ vẫn chạy (mục [2.7](#27-redisson-watchdog-tự-gia-hạn-lock-có-cứu-được-không)) | Gia hạn chỉ để job dài không mất lock oan. An toàn vẫn ở storage                  |

---

## 11. Kiểm chứng

Thuật toán phân tán phải đúng trong **mọi** thứ tự xen kẽ có thể của các sự kiện: leader chồng leader, message trễ, message lặp, node restart giữa chừng. Unit test và integration test thông thường chỉ bao phủ một số ít thứ tự.

### 11.1 TLA+: mô hình hóa và duyệt hết trạng thái

Ví dụ một spec tối giản cho fencing token: các client xin token, có thể bị "pause" (request trễ), và storage chỉ nhận token không nhỏ hơn `maxToken`.

```tla
---------------------------- MODULE Fencing ----------------------------
EXTENDS Naturals, FiniteSets

CONSTANTS Clients, MaxToken

VARIABLES
    nextToken,      \* bộ đếm của lock service
    holder,         \* client đang giữ lock theo lock service
    token,          \* token mỗi client đang tin mình có
    inflight,       \* các request ghi đang trên đường tới storage
    maxSeen,        \* token lớn nhất storage đã chấp nhận
    writes          \* lịch sử các ghi được chấp nhận: tập <<client, token>>

vars == <<nextToken, holder, token, inflight, maxSeen, writes>>

Init ==
    /\ nextToken = 1
    /\ holder = "none"
    /\ token = [c \in Clients |-> 0]
    /\ inflight = {}
    /\ maxSeen = 0
    /\ writes = {}

\* Lock service cấp lock cho c (lease của người trước coi như đã hết hạn)
Acquire(c) ==
    /\ nextToken <= MaxToken
    /\ holder' = c
    /\ token' = [token EXCEPT ![c] = nextToken]
    /\ nextToken' = nextToken + 1
    /\ UNCHANGED <<inflight, maxSeen, writes>>

\* c gửi ghi kèm token nó đang tin (có thể đã cũ)
SendWrite(c) ==
    /\ token[c] > 0
    /\ inflight' = inflight \cup {<<c, token[c]>>}
    /\ UNCHANGED <<nextToken, holder, token, maxSeen, writes>>

\* Storage nhận một request bất kỳ đang trên đường (thứ tự tùy ý = mạng bất đồng bộ)
Deliver(m) ==
    /\ m \in inflight
    /\ inflight' = inflight \ {m}
    /\ IF m[2] >= maxSeen
         THEN /\ maxSeen' = m[2]
              /\ writes' = writes \cup {m}
         ELSE UNCHANGED <<maxSeen, writes>>
    /\ UNCHANGED <<nextToken, holder, token>>

Next ==
    \/ \E c \in Clients : Acquire(c) \/ SendWrite(c)
    \/ \E m \in inflight : Deliver(m)

Spec == Init /\ [][Next]_vars

\* INVARIANT: token của các ghi được chấp nhận không bao giờ giảm theo thời gian
\* (biểu diễn qua: mọi ghi đã chấp nhận đều có token <= maxSeen, và maxSeen không giảm)
WritesBounded == \A w \in writes : w[2] <= maxSeen

\* PROPERTY: maxSeen không bao giờ giảm
MaxSeenMonotonic == [][maxSeen' >= maxSeen]_vars
=========================================================================
```

Bạn có thể thử sửa điều kiện trong `Deliver` thành `TRUE` (tức storage không kiểm token). TLC sẽ đưa ra phản ví dụ: một ghi với token cũ được chấp nhận sau một ghi với token mới.

Các invariant nên kiểm cho hệ thống thật:

| Invariant                 | Ý nghĩa                                                                       |
|---------------------------|-------------------------------------------------------------------------------|
| `AtMostOneLeaderPerEpoch` | Mỗi epoch có tối đa một leader                                                |
| `NoStaleWriteAccepted`    | Không ghi nào có token `< maxSeen` tại thời điểm nó được chấp nhận            |
| `CommittedNeverLost`      | Dữ liệu đã ack cho client thì luôn còn trong trạng thái của mọi leader về sau |
| `LogMatching` (Raft)      | Hai log có entry cùng index và cùng term thì giống nhau toàn bộ phần trước đó |
| `RecoveryIdempotent`      | Chạy bước khôi phục hai lần cho cùng một kết quả                              |

### 11.2 Jepsen: fault injection trên hệ thống thật

- Chạy cluster thật, sinh tải client đồng thời.
- Chủ động gây lỗi: network partition, `SIGSTOP`/`SIGCONT` (giả lập GC pause), lệch đồng hồ, kill rồi restart.
- Ghi lại lịch sử thao tác, rồi kiểm tra tính linearizable bằng Knossos hoặc tính nhất quán transaction bằng Elle.
- Rất nhiều lỗi thực tế của etcd, Consul, MongoDB, Redis, Kafka… đã được Jepsen tìm ra.

### 11.3 Deterministic simulation testing

- Chạy toàn bộ hệ thống (mạng, đồng hồ, đĩa) trong một simulator đơn luồng với seed ngẫu nhiên.
- Mỗi seed cho ra một thứ tự sự kiện cố định, nên lỗi nào tìm được cũng **tái hiện lại 100%**.
- Đây là cách FoundationDB, TigerBeetle và một số hệ thống khác áp dụng.

### 11.4 Ở mức ứng dụng

Với hệ thống CRUD có job hoặc leader, không cần TLA+ thì ít nhất nên viết integration test:

1. Chạy hai instance cùng job.
2. Dùng hook để **pause** instance A ngay sau khi lấy lock (ví dụ bằng `CountDownLatch`).
3. Để lease hết hạn, cho B lấy lock rồi ghi.
4. Thả A ra và kiểm tra: ghi của A **phải bị từ chối**, và A **phải step down**.

---

## 12. Checklist review thiết kế

**Mục đích của lock**

- [ ] Đã xác định lock dùng để **tối ưu hiệu năng** hay vì **tính đúng đắn** (mục 2.4). Nếu vì tính đúng đắn thì bắt buộc phải có thêm ghi có điều kiện tại nơi lưu dữ liệu.

**Nguồn token**

- [ ] Token do nguồn **linearizable** cấp, **tăng đơn điệu nghiêm ngặt**, và **bền vững qua restart**.
- [ ] Không dùng timestamp, UUID, Redis `SET NX` hay Redlock làm token.

**Tài nguyên**

- [ ] Liệt kê đủ **mọi** tài nguyên mà leader ghi vào hoặc gây side effect lên.
- [ ] Mỗi tài nguyên đều kiểm token, hoặc được ghi gián tiếp qua outbox có fencing.
- [ ] Kiểm token và ghi dữ liệu là **một thao tác nguyên tử** (CAS, `UPDATE ... WHERE`, hoặc cùng transaction).
- [ ] Phạm vi của `maxToken` khớp với phạm vi của lock.
- [ ] Side effect không đảo ngược được có **idempotency key tất định**.

**Hành vi khi bị fence**

- [ ] Bị từ chối vì token cũ thì **step down ngay**, không retry.
- [ ] Heartbeat hoặc gia hạn lease chạy tách biệt khỏi phần xử lý nặng, và timeout được chọn dựa trên số liệu pause thực tế.

**Leader mới**

- [ ] Chạy đủ trình tự **fence → xác định đã commit → hoàn tất hoặc hủy → mới nhận ghi**.
- [ ] Không ghi đè dữ liệu **đã ack** cho client.
- [ ] Mọi bước khôi phục **mang epoch** và **idempotent**.
- [ ] Xử lý được trường hợp có leader mới hơn chen vào giữa lúc khôi phục.

**Kiểm chứng**

- [ ] Có ít nhất một test giả lập pause hoặc partition và kiểm tra leader cũ bị chặn.
- [ ] Thuật toán tự cài có mô hình TLA+ hoặc được kiểm bằng fault injection.

---

## 13. Tài liệu tham khảo

**Fencing và distributed lock**

- Martin Kleppmann, *How to do distributed locking* (2016), bài phản biện Redlock và nguồn gốc phổ biến của thuật ngữ "fencing token".
- Salvatore Sanfilippo (antirez), *Is Redlock safe?* (2016), bài phản hồi Kleppmann, xem mục 2.8.
- Martin Kleppmann, *Designing Data-Intensive Applications*, chương 8 *The Trouble with Distributed Systems* (mục *The leader and the lock*, *Fencing tokens*).
- Mike Burrows, *The Chubby lock service for loosely-coupled distributed systems* (OSDI 2006), về sequencer và lock-delay.

**Consensus**

- Michael J. Fischer, Nancy A. Lynch, Michael S. Paterson, *Impossibility of Distributed Consensus with One Faulty Process* (1985), tức kết quả FLP.
- Diego Ongaro, John Ousterhout, *In Search of an Understandable Consensus Algorithm (Raft)*, mục 5.2 tới 5.4 và Figure 8.
- Diego Ongaro, *Consensus: Bridging Theory and Practice* (luận án tiến sĩ), về read, lease và thay đổi membership.
- Leslie Lamport, *Paxos Made Simple*.

**Kafka**

- KIP-101: *Alter Replication Protocol to use Leader Epoch rather than High Watermark for Truncation*.
- KIP-279: *Fix log divergence between leader and follower after fast leader fail over*.
- KIP-320: *Allow fetchers to detect and handle log truncation*.
- KIP-98: *Exactly Once Delivery and Transactional Messaging* (producer epoch, transactional.id).
- KIP-500: *Replace ZooKeeper with a Self-Managed Metadata Quorum* (KRaft).

**Hệ thống khác**

- Tài liệu Apache Hadoop: *HDFS High Availability Using the Quorum Journal Manager*.
- Tài liệu Elasticsearch: *Optimistic concurrency control* (`if_seq_no`, `if_primary_term`).
- Tài liệu ZooKeeper: *ZooKeeper Programmer's Guide*, phần *Consistency Guarantees*.
- Tài liệu etcd: *API guarantees* và package `clientv3/concurrency`.
- Tài liệu Kubernetes client-go: package `tools/leaderelection`.

**Kiểm chứng**

- Leslie Lamport, *Specifying Systems*; Hillel Wayne, *Learn TLA+* (learntla.com).
- Kyle Kingsbury, các báo cáo phân tích tại jepsen.io.
- Will Wilson, *Testing Distributed Systems w/ Deterministic Simulation* (FoundationDB, Strange Loop 2014).
