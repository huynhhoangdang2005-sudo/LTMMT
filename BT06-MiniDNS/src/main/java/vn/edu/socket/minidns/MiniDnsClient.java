package vn.edu.socket.minidns;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Console client. Run one command per invocation; cache is in-memory for this process. */
public final class MiniDnsClient {
    private static final Map<String,CacheValue> CACHE=new ConcurrentHashMap<>();
    private record CacheValue(String response,long expiresAt) { boolean live(){return System.currentTimeMillis()<expiresAt;} }
    private static String id(String group){return "G"+group+"1";}
    private static String udp(String host,int port,String request) throws IOException {
        try(DatagramSocket s=new DatagramSocket()) { s.setSoTimeout(2500); byte[] b=request.getBytes(StandardCharsets.UTF_8);
            s.send(new DatagramPacket(b,b.length,InetAddress.getByName(host),port)); byte[] r=new byte[2048]; DatagramPacket p=new DatagramPacket(r,r.length); s.receive(p); return new String(p.getData(),p.getOffset(),p.getLength(),StandardCharsets.UTF_8); }
    }
    private static String tcp(String host,int port,String request) throws IOException {
        try(Socket s=new Socket()) { s.connect(new InetSocketAddress(host,port),3000); s.setSoTimeout(5000);
            BufferedWriter out=new BufferedWriter(new OutputStreamWriter(s.getOutputStream(),StandardCharsets.UTF_8));
            BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.UTF_8));
            out.write(request); out.newLine(); out.flush(); return in.readLine(); }
    }
    private static InetAddress selectAddress(String interfaceName) throws Exception {
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();
        while(all.hasMoreElements()) { NetworkInterface ni=all.nextElement();
            Enumeration<InetAddress> addresses=ni.getInetAddresses(); while(addresses.hasMoreElements()) { InetAddress a=addresses.nextElement();
                if(a.isLoopbackAddress()||a.isLinkLocalAddress()||!((a instanceof Inet4Address)||a instanceof Inet6Address)) continue;
                if(interfaceName==null||interfaceName.equals("auto")) return a;
                if(interfaceName.equalsIgnoreCase("tailscale")&&isTailscaleAddress(a)) return a;
                if(interfaceName.startsWith("ip:")) { if(a.getHostAddress().equalsIgnoreCase(interfaceName.substring(3))) return a; }
                else if(ni.getName().equals(interfaceName)) return a;
            }
        }
        throw new IllegalStateException("No matching address; use selector tailscale, ip:<address>, or an interface name from NetworkInterface");
    }
    private static InetAddress selectTailscaleAddress(boolean ipv6) throws Exception {
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();
        while(all.hasMoreElements()) { NetworkInterface ni=all.nextElement();
            Enumeration<InetAddress> addresses=ni.getInetAddresses(); while(addresses.hasMoreElements()) { InetAddress a=addresses.nextElement();
                if(a.isLoopbackAddress()||a.isLinkLocalAddress()||!isTailscaleAddress(a)) continue;
                if(ipv6==(a instanceof Inet6Address)) return a;
            }
        }
        throw new IllegalStateException("Máy này không tìm thấy địa chỉ Tailscale "+(ipv6?"IPv6":"IPv4")+".");
    }
    private static boolean isTailscaleAddress(InetAddress a) {
        byte[] b=a.getAddress();
        if(a instanceof Inet4Address) return (b[0]&255)==100 && (b[1]&0xc0)==64;
        byte[] prefix={(byte)0xfd,0x7a,0x11,0x5c,(byte)0xa1,(byte)0xe0};
        for(int i=0;i<prefix.length;i++) if(b[i]!=prefix[i]) return false;
        return true;
    }
    public static void main(String[] a) throws Exception {
        if(a.length<5) { System.out.println("Usage: MiniDnsClient <group2> <server> <tcpPort> <udpPort> <register|query|all|connect|bench|shell> ...\n register <name> <interface|tailscale|ip:address> <url|-> [ttl]\n query <name> <A|AAAA|URL> [cache]\n bench <name> <A|AAAA|URL> [samples>=3]\n all\n connect <name> <port> [A|AAAA]\n shell: register <name> <interface|tailscale|ip:address> <url|-> [ttl], query <name> <A|AAAA|URL> [cache], all, connect <name> <port> [A|AAAA], exit"); return; }
        String group=a[0], host=a[1], prefix=id(group); int tcpPort=Integer.parseInt(a[2]), udpPort=Integer.parseInt(a[3]); String cmd=a[4];
        if(cmd.equals("shell")) { interactive(group,host,tcpPort,udpPort); return; }
        switch(cmd) {
            case "register" -> { if(a.length<8) throw new IllegalArgumentException("register <name> <interface|auto> <url|-> [ttl]");
                InetAddress ip=selectAddress(a[6]); int ttl=a.length>8?Integer.parseInt(a[8]):300;
                System.out.println(tcp(host,tcpPort,prefix+"|REGISTER|"+a[5]+"|"+ip.getHostAddress()+"|"+a[7]+"|"+ttl)); }
            case "query" -> { query(group,host,tcpPort,udpPort,a[5],a[6],a.length>7&&Boolean.parseBoolean(a[7])); }
            case "all" -> { String response=udp(host,udpPort,prefix+"|ALL"); if(response.contains("|TRUNCATED|")) response=tcp(host,tcpPort,prefix+"|ALL"); System.out.println(response); }
            case "bench" -> benchmark(group,host,tcpPort,udpPort,a[5],a[6],a.length>7?Integer.parseInt(a[7]):3);
            case "connect" -> { String type=a.length>7?a[7]:"A"; String response=udp(host,udpPort,prefix+"|QUERY|"+a[5]+"|"+type);
                if(response.contains("|TRUNCATED|")) response=tcp(host,tcpPort,prefix+"|QUERY|"+a[5]+"|"+type);
                String[] parts=response.split("\\|"); if(parts.length<6||!parts[1].equals("OK")) throw new IOException("Name resolution failed: "+response);
                try(Socket ignored=new Socket()) { ignored.connect(new InetSocketAddress(InetAddress.getByName(parts[4]),Integer.parseInt(a[6])),3000); System.out.println("TCP connected to "+parts[4]+":"+a[6]); } }
            default -> throw new IllegalArgumentException("Unknown command: "+cmd);
        }
    }
    private static void query(String group,String host,int tcpPort,int udpPort,String name,String type,boolean useCache) throws IOException {
        String key=name.toLowerCase(Locale.ROOT)+"|"+type.toUpperCase(Locale.ROOT); long start=System.nanoTime();
        CacheValue cv=CACHE.get(key); boolean hit=useCache&&cv!=null&&cv.live();
        String response=hit?cv.response():udp(host,udpPort,id(group)+"|QUERY|"+name+"|"+type);
        if(response.contains("|TRUNCATED|")) response=tcp(host,tcpPort,id(group)+"|QUERY|"+name+"|"+type);
        if(response.contains("|OK|")) { long ttl=300; int at=response.lastIndexOf("TTL="); if(at>=0) try{ttl=Long.parseLong(response.substring(at+4));}catch(NumberFormatException ignored){} CACHE.put(key,new CacheValue(response,System.currentTimeMillis()+ttl*1000)); }
        double ms=(System.nanoTime()-start)/1_000_000.0;
        System.out.printf("%s%nsource=%s elapsed=%.3f ms%n",response,hit?"cache":"network",ms);
    }
    private static void interactive(String group,String host,int tcpPort,int udpPort) throws IOException {
        try(BufferedReader console=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))) {
            while(true) {
                System.out.println("\n===== MINI DNS NHÓM "+group+" =====");
                System.out.println("1. Đăng ký tên và IP Tailscale của máy này");
                System.out.println("2. Tra cứu tên");
                System.out.println("3. Ping IP");
                System.out.println("4. Kết nối TCP theo tên đã tra cứu");
                System.out.println("5. Xem tất cả bản ghi");
                System.out.println("6. Đo thời gian UDP/TCP/cache");
                System.out.println("0. Thoát");
                String choice=ask(console,"Chọn thao tác: ");
                try {
                    switch(choice) {
                        case "1" -> {
                            String name=ask(console,"Tên máy (ví dụ may-client.nhom06): ");
                            String url=ask(console,"URL dịch vụ (không có thì nhập -): ");
                            String ttlText=ask(console,"TTL giây [300]: "); int ttl=ttlText.isBlank()?300:Integer.parseInt(ttlText);
                            String family=ask(console,"Đăng ký IP (1 IPv4/A, 2 IPv6/AAAA, 3 cả hai): ");
                            if(family.equals("1")||family.equals("3")) registerTailscale(host,tcpPort,group,name,url,ttl,false);
                            if(family.equals("2")||family.equals("3")) registerTailscale(host,tcpPort,group,name,url,ttl,true);
                            if(!family.equals("1")&&!family.equals("2")&&!family.equals("3")) throw new IllegalArgumentException("Chọn 1, 2 hoặc 3.");
                        }
                        case "2" -> {
                            String name=ask(console,"Tên cần tra cứu: ");
                            String type=ask(console,"Loại bản ghi (A/AAAA/URL): ").toUpperCase(Locale.ROOT);
                            String cache=ask(console,"Dùng cache? (y/n): ");
                            query(group,host,tcpPort,udpPort,name,type,cache.equalsIgnoreCase("y"));
                        }
                        case "3" -> pingAddress(ask(console,"Nhập IP cần ping: "));
                        case "4" -> {
                            String name=ask(console,"Tên dịch vụ: ");
                            int port=Integer.parseInt(ask(console,"Cổng dịch vụ (ví dụ 8080): "));
                            String type=ask(console,"Loại bản ghi (A/AAAA): ").toUpperCase(Locale.ROOT);
                            if(!type.equals("A")&&!type.equals("AAAA")) throw new IllegalArgumentException("Chọn A hoặc AAAA.");
                            String request=id(group)+"|QUERY|"+name+"|"+type;
                            String r=udp(host,udpPort,request);
                            if(r.contains("|TRUNCATED|")) r=tcp(host,tcpPort,request);
                            String[] fields=r.split("\\|");
                            if(fields.length<6||!fields[1].equals("OK")) throw new IOException("Không tìm thấy tên: "+r);
                            try(Socket target=new Socket()) { target.connect(new InetSocketAddress(InetAddress.getByName(fields[4]),port),3000); System.out.println("Kết nối TCP thành công tới "+fields[4]+":"+port); }
                        }
                        case "5" -> { String r=udp(host,udpPort,id(group)+"|ALL"); if(r.contains("|TRUNCATED|")) r=tcp(host,tcpPort,id(group)+"|ALL"); System.out.println(r); }
                        case "6" -> {
                            String name=ask(console,"Tên đã đăng ký: ");
                            String type=ask(console,"Loại bản ghi (A/AAAA/URL): ").toUpperCase(Locale.ROOT);
                            String count=ask(console,"Số mẫu [10]: "); benchmark(group,host,tcpPort,udpPort,name,type,count.isBlank()?10:Integer.parseInt(count));
                        }
                        case "0" -> { System.out.println("Đã thoát Mini DNS client."); return; }
                        default -> System.out.println("Vui lòng chọn 0, 1, 2, 3, 4, 5 hoặc 6.");
                    }
                } catch(Exception e) { System.out.println("Thao tác chưa thành công: "+e.getMessage()); }
            }
        }
    }
    private static String ask(BufferedReader console,String prompt) throws IOException {
        System.out.print(prompt); System.out.flush(); String value=console.readLine();
        if(value==null) throw new EOFException("Đầu vào đã đóng."); return value.trim();
    }
    private static void registerTailscale(String host,int tcpPort,String group,String name,String url,int ttl,boolean ipv6) throws Exception {
        InetAddress address=selectTailscaleAddress(ipv6);
        System.out.println("IP Tailscale "+(ipv6?"IPv6":"IPv4")+": "+address.getHostAddress());
        System.out.println(tcp(host,tcpPort,id(group)+"|REGISTER|"+name+"|"+address.getHostAddress()+"|"+url+"|"+ttl));
    }
    private static void pingAddress(String address) throws IOException,InterruptedException {
        InetAddress parsed=InetAddress.getByName(address); // Validate that the supplied value is a usable IP/host.
        boolean windows=System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        boolean ipv6=parsed instanceof Inet6Address;
        String[] command;
        if(windows) command=ipv6?new String[]{"ping","-6","-n","1","-w","3000",address}:new String[]{"ping","-n","1","-w","3000",address};
        else if(ipv6&&System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")) command=new String[]{"ping6","-c","1","-W","3",address};
        else if(ipv6) command=new String[]{"ping","-6","-c","1","-W","3",address};
        else command=new String[]{"ping","-c","1","-W","3",address};
        Process process=new ProcessBuilder(command)
                .redirectErrorStream(true).start();
        try(BufferedReader output=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))) {
            for(String line;(line=output.readLine())!=null;) System.out.println(line);
        }
        if(!process.waitFor(5,TimeUnit.SECONDS)) { process.destroyForcibly(); System.out.println("Ping hết thời gian chờ."); }
        else if(process.exitValue()!=0) System.out.println("Ping không nhận được phản hồi. Có thể máy đích chặn ICMP hoặc không truy cập được.");
    }
    private static void benchmark(String group,String host,int tcpPort,int udpPort,String name,String type,int samples) throws IOException {
        if(samples<3) throw new IllegalArgumentException("Use at least 3 samples per condition");
        String key=name.toLowerCase(Locale.ROOT)+"|"+type.toUpperCase(Locale.ROOT), request=id(group)+"|QUERY|"+name+"|"+type;
        String file="bt06_benchmark_"+System.currentTimeMillis()+".csv";
        String warm=udp(host,udpPort,request); long ttl=300; int ttlAt=warm.lastIndexOf("TTL="); if(ttlAt>=0) try{ttl=Long.parseLong(warm.substring(ttlAt+4));}catch(NumberFormatException ignored){} CACHE.put(key,new CacheValue(warm,System.currentTimeMillis()+ttl*1000));
        Map<String,Long> totals=new LinkedHashMap<>(); totals.put("UDP_no_cache",0L); totals.put("TCP_no_cache",0L); totals.put("cache_hit",0L);
        try(BufferedWriter csv=Files.newBufferedWriter(Path.of(file),StandardCharsets.UTF_8)) {
            csv.write("sample,condition,name,type,elapsed_ms,response\n");
            for(int i=1;i<=samples;i++) {
                for(String condition:totals.keySet()) {
                    long start=System.nanoTime(); String response;
                    if(condition.equals("UDP_no_cache")) response=udp(host,udpPort,request);
                    else if(condition.equals("TCP_no_cache")) response=tcp(host,tcpPort,request);
                    else {
                        CacheValue value=CACHE.get(key);
                        if(value==null||!value.live()) { String warmed=udp(host,udpPort,request); value=new CacheValue(warmed,System.currentTimeMillis()+1000); CACHE.put(key,value); }
                        response=value.response();
                    }
                    long elapsed=System.nanoTime()-start; totals.put(condition,totals.get(condition)+elapsed);
                    csv.write(i+","+condition+","+name+","+type+","+String.format(Locale.ROOT,"%.3f",elapsed/1_000_000.0)+",\""+response.replace("\"","\"\"")+"\"\n");
                }
            }
        }
        System.out.println("CSV written: "+Path.of(file).toAbsolutePath());
        totals.forEach((condition,nanos)->System.out.printf("%s mean over %d samples: %.3f ms%n",condition,samples,nanos/(double)samples/1_000_000.0));
        System.out.println("Use the measured CSV values and record the actual network conditions in the report.");
    }
}
