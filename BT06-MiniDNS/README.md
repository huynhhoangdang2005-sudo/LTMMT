# BT06 – Mini DNS

Ứng dụng Java 17 console độc lập cho BT06, nhóm 06. Nó hỗ trợ đăng ký tên với địa chỉ lấy từ `NetworkInterface`, truy vấn A/AAAA/URL qua UDP, lỗi NXDOMAIN, danh sách bản ghi, cắt câu trả lời UDP trên 512 byte và hỏi lại qua TCP, cache TTL trong client, và kết nối TCP tới dịch vụ bằng tên đã phân giải. Cấu hình demo: một Mac chạy server, MacBook khác chạy client; hai máy tham gia cùng Tailscale tailnet nhưng kết nối Internet qua hai mạng vật lý khác nhau.

## Cổng và định danh nhóm

Theo đề, nhóm 06 dùng TCP `6060`, UDP `6061`; mọi yêu cầu/phản hồi bắt đầu bằng định danh 4 byte `G061`. Tỉ lệ mất gói giả lập riêng của nhóm là `5% × ((06 mod 3) + 1) = 5%`. Mặc định server cũng chạy với cấu hình nhóm 06. Nhóm cần ghi lại điều kiện và kết quả đo thực tế; hướng dẫn bài yêu cầu tạo mất gói ở tầng mạng để so sánh TCP/UDP.

## Mở và chạy trong NetBeans

Mở NetBeans, chọn **File → Open Project**, rồi chọn thư mục `BT06-MiniDNS` (thư mục có `pom.xml`). Cần JDK 17+ và Maven được NetBeans bật.

- **Mac (server):** chọn cấu hình `default` nếu NetBeans hiển thị bộ chọn cấu hình, rồi bấm **Run Project**. `nbactions.xml` cấu hình Run để chạy `MiniDnsServer` với mã nhóm 06.
- **MacBook khác (client):** chép cả thư mục project sang MacBook, cài Java 17+, NetBeans và Tailscale, đăng nhập cùng tailnet với server, mở project trong NetBeans, chọn cấu hình **macbook-client**, rồi bấm **Run Project**. Cấu hình này chạy `MiniDnsClient` trỏ đến Tailscale IP của máy server (`SERVER_TAILSCALE_IP`; thay bằng IP hiện tại của máy chủ) và mở shell tương tác. Nếu IP server đổi, sửa IP trong `exec.appArgs` của cấu hình `macbook-client` trong `nbactions.xml`.
- **Windows (client tùy chọn):** dùng cấu hình `windows-client` tương tự nếu cần đổi lại laptop Windows.
- Trong cửa sổ Output của client, chọn số trong menu để đăng ký IP Tailscale (IPv4, IPv6 hoặc cả hai cho cùng tên), tra cứu tên, ping IP, kết nối TCP, xem bản ghi hoặc đo thời gian. Chọn `0` để dừng client.

Để build trong IDE, nhấp phải project → **Clean and Build**. Không cần thư viện ngoài.

Nếu NetBeans không hiện cấu hình `macbook-client`, vào **Run Maven → Goals** trên project và chạy `process-classes exec:java` với properties `exec.mainClass=vn.edu.socket.minidns.MiniDnsClient` và `exec.appArgs="06 SERVER_TAILSCALE_IP 6060 6061 shell"`.

## Chạy

Khởi động server trên máy có thể truy cập từ các máy thành viên:

```sh
java -cp target/classes vn.edu.socket.minidns.MiniDnsServer 06
```

Server nhóm 06 lắng nghe TCP 6060 và UDP 6061 trên mọi giao diện. Tùy chọn: thêm `<tcpPort> <udpPort>` sau mã nhóm. Cài Tailscale trên Mac và laptop Windows từ [tailscale.com/download](https://tailscale.com/download), đăng nhập cả hai vào cùng tailnet (personal plan miễn phí hỗ trợ nhóm nhỏ), rồi lấy IP Tailscale của Mac bằng `tailscale ip -4` hoặc trong ứng dụng Tailscale. Mở quyền firewall macOS cho TCP 6060 và UDP 6061 nếu được hỏi. Để chứng minh hai mạng vật lý, Mac có thể dùng Wi-Fi nhà/trường còn laptop Windows dùng hotspot điện thoại/4G hoặc một Wi-Fi khác; không bật cùng một điểm phát Wi-Fi cho cả hai.

Trên Windows, cài Java 17 trở lên và Tailscale, đăng nhập cùng tailnet. Dùng `ipconfig` để ghi mạng vật lý đang dùng và lấy địa chỉ Tailscale của Mac từ ứng dụng Tailscale. Nếu chạy ngoài NetBeans, biên dịch:

```powershell
mvn package
```

Khởi động Mini DNS server trên Mac trước. Đăng ký tên cho Mac tại chính máy server để Windows có bản ghi đích:

```sh
java -cp target/classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 register may-mac.nhom06 tailscale http://may-mac.nhom06:8080 300
```

Sau đó, trên Windows chạy client và thay `SERVER_TAILSCALE_IP` bằng IP Tailscale của Mac:

```powershell
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 register may-windows.nhom06 tailscale http://may-windows.nhom06:8080 300
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 query may-mac.nhom06 A false
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 query may-mac.nhom06 A true
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 query may-mac.nhom06 URL false
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 all
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 connect may-mac.nhom06 8080
java -cp target\classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 bench may-mac.nhom06 A 10
```

Nếu Windows không dùng Maven, biên dịch bằng JDK 17:

```powershell
New-Item -ItemType Directory -Force out | Out-Null
javac --release 17 -d out src\main\java\vn\edu\socket\minidns\*.java
java -cp out vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 query may-mac.nhom06 A false
```

Đăng ký với selector `tailscale` dò địa chỉ tailnet IPv4/IPv6 trên `NetworkInterface`, thay vì lấy nhầm IP Wi-Fi riêng. Có thể truyền tên interface cụ thể hoặc `ip:<địa chỉ>` nếu cần chọn chính xác. `auto` chọn địa chỉ đầu tiên không phải loopback/link-local và không phù hợp nếu máy có nhiều card mạng. Đăng ký cần kết nối TCP tới server; truy vấn thông thường dùng UDP. TTL mặc định 300 giây.

Để đo cache trong cùng một lần chạy (cache của tiến trình), mở shell tương tác (hoặc chạy cấu hình `windows-client` trong NetBeans):

```sh
java -cp target/classes vn.edu.socket.minidns.MiniDnsClient 06 SERVER_TAILSCALE_IP 6060 6061 shell
register may-windows.nhom06 tailscale - 300
query may-an.nhom06 A false
query may-an.nhom06 A true
exit
```

`bench` chạy ít nhất 3 mẫu cho từng điều kiện UDP không cache, TCP không cache và cache hit; nó ghi CSV `bt06_benchmark_<timestamp>.csv` vào thư mục hiện hành và in trung bình. Đo trong cùng điều kiện mạng, chạy riêng khi mất gói 0% và khi bật 5% ở tầng mạng; lưu mỗi CSV và dùng số đo của nhóm để điền bảng/vẽ biểu đồ báo cáo. Các lệnh mẫu không đại diện cho số liệu đo.

## Giao thức gói tin

Nội dung UTF-8, các trường phân cách `|`; định danh 4 byte đầu là `Gxx1`. UDP gửi một datagram cho mỗi yêu cầu và bị giới hạn phản hồi tối đa 512 byte. TCP dùng một dòng yêu cầu và một dòng phản hồi.

```text
G061|REGISTER|name|ip|url-or--|ttlSeconds
G061|QUERY|name|A-or-AAAA-or-URL
G061|ALL
G061|OK|type|name|value|TTL=seconds
G061|ERR|NXDOMAIN|name
G061|TRUNCATED|Use TCP
``

Lưu ý: kho bản ghi nằm trong RAM server và mất khi server dừng. Dữ liệu đăng ký lấy địa chỉ tại thời điểm đăng ký; đăng ký lại khi địa chỉ Tailscale thay đổi. Tailscale không cần mở port-forward trên router; vẫn phải bảo đảm cả hai thiết bị online và được phép giao tiếp theo ACL/firewall. Câu hỏi phân tích về DNS thật cần nhóm tự bắt một truy vấn DNS bằng Wireshark và so sánh với giao thức này.
