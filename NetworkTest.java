import java.net.Socket;
import java.net.InetSocketAddress;
import com.sun.net.httpserver.HttpServer;

public class NetworkTest {

    public static void main(String[] args) throws Exception {

        String host = "mysql-29298dc7-omkarpisal369-3d2a.b.aivencloud.com";
        int port = 13775;

        System.out.println("Testing Aiven TCP connectivity...");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 15000);
            System.out.println("RESULT: TCP CONNECTION SUCCESSFUL");
        } catch (Exception e) {
            System.out.println("RESULT: TCP CONNECTION FAILED");
            System.out.println("ERROR: " + e.getMessage());
        }

        int serverPort = Integer.parseInt(
                System.getenv().getOrDefault("PORT", "10000")
        );

        HttpServer server = HttpServer.create(
                new InetSocketAddress("0.0.0.0", serverPort), 0
        );

        server.createContext("/", exchange -> {
            byte[] response = "Network diagnostic running".getBytes();
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        server.start();
        System.out.println("HTTP server started on port " + serverPort);
    }
}