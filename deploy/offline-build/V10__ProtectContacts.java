package db.migration;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import com.aies.security.ContactCipher;

public class V10__ProtectContacts extends BaseJavaMigration {
    public void migrate(Context context) throws Exception {
        if (System.getenv("AIES_CONTACT_KEY") == null) throw new IllegalStateException("Contact key required");
        var c = context.getConnection();
        try (var stmt = c.createStatement()) {
            stmt.execute("ALTER TABLE sys_user MODIFY phone VARCHAR(63) COLLATE utf8mb4_unicode_ci NULL,"
                + " MODIFY email VARCHAR(384) COLLATE utf8mb4_unicode_ci NULL");
        }
        try (var stmt = c.createStatement();
             var rows = stmt.executeQuery("SELECT id,phone,email FROM sys_user");
             var u = c.prepareStatement("UPDATE sys_user SET phone=?,email=?,update_time=update_time WHERE id=?")) {
            while (rows.next()) {
                for (int i=1;i<=2;i++) {
                    String column = i==1 ? "phone":"email";
                    String raw = rows.getString(column);
                    u.setString(i, ContactCipher.encode(column,ContactCipher.decode(column,raw)));
                }
                u.setLong(3,rows.getLong(1));
                u.executeUpdate();
            }
        }
    }
}
