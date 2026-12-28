import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * 하이버네이트가 보내는 SQL을 부른 애플리케이션 코드의 위치와 함께 파일에 남긴다. `trace.mjs`가 컴파일해 서버에 끼워 넣는다.
 * 파일은 시스템 속성 `trace.file`로 정하며 한 줄은 `SQLTRACE<탭>SQL<탭>클래스.메서드:줄`이다.
 */
public class TraceInspector implements StatementInspector {
    private static final Path FILE = Path.of(System.getProperty("trace.file"));

    @Override
    public String inspect(String sql) {
        String caller = StackWalker.getInstance().walk(frames -> frames
            .filter(f -> f.getClassName().startsWith("dev.yona.") && !f.getClassName().contains("$$"))
            .findFirst().map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber()).orElse("(애플리케이션 밖)"));
        String line = "SQLTRACE\t" + sql.replaceAll("\\s+", " ") + "\t" + caller + "\n";
        synchronized (TraceInspector.class) {
            try {
                Files.writeString(FILE, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return sql;
    }
}
