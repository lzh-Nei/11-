import com.aies.security.SecretBox;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class ProtectOffline {
    public static void main(String[] args) throws Exception {
        Properties p = new Properties();
        try (var input = Files.newInputStream(Path.of(args[0]))) {
            p.load(input);
        }
        for (var entry : Map.of("LAB_DB","spring.datasource.password", "LAB_JWT","jwt.secret",
                "LAB_MINIO","filestorage.secret-key", "LAB_AI","ai.config-secret").entrySet()) {
            String name = entry.getValue();
            String value = p.getProperty(entry.getKey());
            if (value == null || value.isBlank()) throw new IllegalStateException(name);
            String encoded = SecretBox.seal(System.getenv("AIES_CONFIG_MASTER_KEY"),name,
                    value.getBytes(StandardCharsets.UTF_8));
            System.out.println(name + "=ENC(v1:" + encoded + ")");
        }
    }
}
