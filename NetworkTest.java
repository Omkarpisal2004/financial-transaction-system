import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.SQLException;
import java.net.InetSocketAddress;
import com.sun.net.httpserver.HttpServer;

public class NetworkTest {

    public static void main(String[] args) throws Exception {

        System.out.println("Starting MySQL JDBC connectivity test...");

        String url = System.getenv("DB_URL");
        String username = System.getenv("DB_USERNAME");
        String password = System.getenv("DB_PASSWORD");

        try {
            if (url == null || username == null || password == null) {
                throw new IllegalStateException(
                        "Required database environment variables are missing."
                );
            }

            try (Connection connection =
                         DriverManager.getConnection(url, username, password)) {

                System.out.println("RESULT: MYSQL CONNECTION SUCCESSFUL");

                try (Statement statement = connection.createStatement();
                     ResultSet result = statement.executeQuery("SELECT 1")) {

                    if (result.next()) {
                        System.out.println(
                                "SQL TEST SUCCESSFUL: " + result.getInt(1)
                        );
                    }
                }
            }

        } catch (Exception e) {
            System.out.println("RESULT: MYSQL CONNECTION FAILED");
            System.out.println("ERROR TYPE: " + e.getClass().getName());
            System.out.println("ERROR: " + e.getMessage());

            if (e instanceof SQLException sqlException) {
                System.out.println("SQL STATE: " + sqlException.getSQLState());
                System.out.println("ERROR CODE: " + sqlException.getErrorCode());
            }
        }

        int serverPort = Integer.parseInt(
                System.getenv().getOrDefault("PORT", "10000")
        );

        HttpServer server = HttpServer.create(
                new InetSocketAddress("0.0.0.0", serverPort), 0
        );

        server.createContext("/", exchange -> {
            byte[] response = "MySQL diagnostic running".getBytes();
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        server.start();

        System.out.println("HTTP server started on port " + serverPort);
    }
}