package vn.edu.socket.minidns;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Mini DNS demonstrator: UDP lookups, TCP fallback, registration, TTL and A/AAAA/URL records. */
public final class MiniDnsServer {
    private static final int MAX_UDP_RESPONSE = 512;
    private final String group;
    private final int tcpPort, udpPort;
    private final ConcurrentMap<String, Record> records = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newCachedThreadPool();

    private record Record(String ipv4, String ipv6, String url, long expiresAt) {
        boolean expired() { return System.currentTimeMillis() >= expiresAt; }
        long remainingSeconds() { return Math.max(0, (expiresAt-System.currentTimeMillis())/1000); }
    }

    private MiniDnsServer(String group, int tcpPort, int udpPort) { this.group=group; this.tcpPort=tcpPort; this.udpPort=udpPort; }
    private String id() { return "G"+group+"1"; }

    private void run() throws IOException {
        ServerSocket tcp = new ServerSocket(tcpPort);
        DatagramSocket udp = new DatagramSocket(udpPort);
        System.out.printf("Mini DNS listening TCP %d, UDP %d; packet id %s%n", tcpPort, udpPort, id());
        workers.submit(() -> acceptTcp(tcp));
        while (!udp.isClosed()) {
            byte[] buf=new byte[2048]; DatagramPacket p=new DatagramPacket(buf,buf.length); udp.receive(p);
            workers.submit(() -> answerUdp(udp,p));
        }
    }
    private void acceptTcp(ServerSocket server) {
        while (!server.isClosed()) try { Socket s=server.accept(); workers.submit(() -> handleTcp(s)); }
        catch(IOException e) { if(!server.isClosed()) System.err.println("TCP accept: "+e.getMessage()); }
    }
    private void handleTcp(Socket s) {
        try(s; BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.UTF_8));
            BufferedWriter out=new BufferedWriter(new OutputStreamWriter(s.getOutputStream(),StandardCharsets.UTF_8))) {
            String req=in.readLine();
            if(!validId(req)) { logBadId("TCP"); return; }
            out.write(process(req,true)); out.newLine(); out.flush();
        } catch(IOException e) { System.err.println("TCP client: "+e.getMessage()); }
    }
    private void answerUdp(DatagramSocket socket, DatagramPacket p) {
        String req=new String(p.getData(),p.getOffset(),p.getLength(),StandardCharsets.UTF_8);
        if(!validId(req)) { logBadId("UDP"); return; }
        String response=process(req,false); byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_UDP_RESPONSE) bytes=(id()+"|TRUNCATED|Use TCP").getBytes(StandardCharsets.UTF_8);
        try { socket.send(new DatagramPacket(bytes,bytes.length,p.getSocketAddress())); }
        catch(IOException e) { System.err.println("UDP reply: "+e.getMessage()); }
    }
    private String process(String request, boolean tcp) {
        if(request==null || !request.startsWith(id()+"|")) {
            logBadId(tcp?"TCP":"UDP");
            return id()+"|ERR|BAD_ID";
        }
        String[] a=request.split("\\|",-1);
        try {
            return switch(a[1]) {
                case "REGISTER" -> register(a);
                case "QUERY" -> query(a,tcp);
                case "ALL" -> all(tcp);
                default -> id()+"|ERR|UNKNOWN_COMMAND";
            };
        } catch(Exception e) { return id()+"|ERR|"+safe(e.getMessage()); }
    }
    private boolean validId(String request) { return request!=null&&request.startsWith(id()+"|"); }
    private void logBadId(String transport) { System.err.printf("Dropped packet with wrong group/version over %s%n",transport); }
    private String register(String[] a) throws Exception {
        if(a.length<6) throw new IllegalArgumentException("REGISTER name ip url ttlSeconds");
        String name=validName(a[2]); InetAddress ip=InetAddress.getByName(a[3]);
        String url=a[4].equals("-")?"":a[4]; long ttl=Math.max(1,Math.min(86400,Long.parseLong(a[5])));
        String address=ip.getHostAddress();
        int scope=address.indexOf('%');
        if(scope>=0) address=address.substring(0,scope); // Interface scopes such as %utun4 are local to this Mac, not part of a DNS AAAA record.
        String canonicalAddress=address;
        long expiresAt=System.currentTimeMillis()+ttl*1000;
        records.compute(name,(key,old)->{
            if(old==null||old.expired()) old=new Record(null,null,"",expiresAt);
            String ipv4=old.ipv4(), ipv6=old.ipv6();
            if(ip instanceof Inet4Address) ipv4=canonicalAddress; else ipv6=canonicalAddress;
            String savedUrl=url.isEmpty()?old.url():url;
            return new Record(ipv4,ipv6,savedUrl,expiresAt);
        });
        return id()+"|OK|REGISTERED|"+name+"|"+ttl;
    }
    private String query(String[] a, boolean tcp) throws Exception {
        if(a.length<4) throw new IllegalArgumentException("QUERY name type");
        String name=validName(a[2]); Record r=records.get(name);
        if(r==null || r.expired()) { records.remove(name,r); return id()+"|ERR|NXDOMAIN|"+name; }
        String type=a[3].toUpperCase(Locale.ROOT), value;
        if(type.equals("URL")) value=r.url().isEmpty()?"-":r.url();
        else if(type.equals("A")) { if(r.ipv4()==null) return id()+"|ERR|NO_RECORD|A"; value=r.ipv4(); }
        else if(type.equals("AAAA")) { if(r.ipv6()==null) return id()+"|ERR|NO_RECORD|AAAA"; value=r.ipv6(); }
        else throw new IllegalArgumentException("record type must be A, AAAA or URL");
        return id()+"|OK|"+type+"|"+name+"|"+value+"|TTL="+r.remainingSeconds();
    }
    private String all(boolean tcp) {
        long now=System.currentTimeMillis(); records.entrySet().removeIf(e->e.getValue().expiresAt()<now);
        StringJoiner j=new StringJoiner(","); records.forEach((n,r)->{
            List<String> values=new ArrayList<>();
            if(r.ipv4()!=null) values.add("A="+r.ipv4());
            if(r.ipv6()!=null) values.add("AAAA="+r.ipv6());
            if(!r.url().isEmpty()) values.add("URL="+r.url());
            j.add(n+"{"+String.join(";",values)+"}");
        });
        return id()+"|OK|ALL|"+j;
    }
    private static String validName(String n) { if(!n.matches("[A-Za-z0-9.-]{1,253}")) throw new IllegalArgumentException("invalid name"); return n.toLowerCase(Locale.ROOT); }
    private static String safe(String s) { return s==null?"ERROR":s.replace('|',' ').replace('\n',' '); }
    public static void main(String[] args) throws Exception {
        String group=args.length>0?args[0]:"06"; int base=6000+10*Integer.parseInt(group);
        int tcp=args.length>1?Integer.parseInt(args[1]):base, udp=args.length>2?Integer.parseInt(args[2]):tcp+1;
        new MiniDnsServer(group,tcp,udp).run();
    }
}
