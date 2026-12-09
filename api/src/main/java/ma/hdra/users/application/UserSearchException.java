package ma.hdra.users.application;

/** A search the API answers with 400. */
public class UserSearchException extends RuntimeException {

    public UserSearchException(String message) {
        super(message);
    }
}
