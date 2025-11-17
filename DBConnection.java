import java.sql.*;

public class DBConnection {

    private static final String URL =
        "jdbc:mysql://localhost:3306/ride_booking?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true";

    private static final String USER = "root";
    private static final String PASS = "Sunil@0403";

    public static Connection getConnection() {
        try {
            Connection c = DriverManager.getConnection(URL, USER, PASS);
            // Optional: uncomment to see successful connections
            // System.out.println("DB Connection OK");
            return c;
        } catch (SQLException e) {
            System.out.println("DB getConnection() failed: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }
}
