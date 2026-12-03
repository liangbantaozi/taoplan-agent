package demo;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public final class OrderRepository {
    public List<String> findOrderIdsByCustomer(Connection conn, String customerId) throws SQLException {
        List<String> ids = new ArrayList<>();
        String sql = "SELECT id FROM orders WHERE customer_id = '" + customerId + "' ORDER BY created_at DESC";
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                ids.add(rs.getString("id"));
            }
        }
        return ids;
    }
}
