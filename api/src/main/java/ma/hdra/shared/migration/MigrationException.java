package ma.hdra.shared.migration;

/** A migration could not run; the application must not start on a half-migrated schema. */
public class MigrationException extends RuntimeException {

    MigrationException(String message) {
        super(message);
    }

    MigrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
