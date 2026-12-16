package ma.hdra.messaging.adapter.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mongodb.MongoException;
import com.mongodb.client.ClientSession;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import ma.hdra.messaging.application.MessageRepository.DeleteOutcome;
import ma.hdra.messaging.application.MessageRepository.DeleteResult;
import org.junit.jupiter.api.Test;

/** Every branch of the delete retry loop, on a mocked session (the IT covers the real transaction). */
class DeleteTransactionLoopTest {

    final ClientSession session = mock(ClientSession.class);
    final AtomicInteger runs = new AtomicInteger();
    final DeleteResult deleted = new DeleteResult(DeleteOutcome.DELETED, "media/key", 9);

    Supplier<DeleteResult> work() {
        return () -> {
            runs.incrementAndGet();
            return deleted;
        };
    }

    static MongoException labelled(String label) {
        var e = new MongoException(label);
        e.addLabel(label);
        return e;
    }

    static final String TRANSIENT = MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL;
    static final String UNKNOWN = MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL;

    @Test
    void commitsOnceAndReturnsTheResult() {
        var result = MongoMessageRepository.inTransaction(session, work());

        assertThat(result).isSameAs(deleted);
        assertThat(runs).hasValue(1);
        verify(session).startTransaction(MongoMessageRepository.DELETE_TRANSACTION);
        verify(session).commitTransaction();
        verify(session, never()).abortTransaction();
    }

    @Test
    void aTransientErrorRerunsTheWholeTransaction() {
        when(session.hasActiveTransaction()).thenReturn(true);
        var failOnce = new AtomicInteger();
        Supplier<DeleteResult> work = () -> {
            runs.incrementAndGet();
            if (failOnce.getAndIncrement() == 0) {
                throw labelled(TRANSIENT);
            }
            return deleted;
        };

        assertThat(MongoMessageRepository.inTransaction(session, work)).isSameAs(deleted);
        assertThat(runs).hasValue(2);
        verify(session, times(2)).startTransaction(any());
        verify(session).abortTransaction();
        verify(session).commitTransaction();
    }

    @Test
    void transientErrorsOnEveryAttemptAnswerBusy() {
        Supplier<DeleteResult> work = () -> {
            runs.incrementAndGet();
            throw labelled(TRANSIENT);
        };

        assertThat(MongoMessageRepository.inTransaction(session, work).outcome())
                .isEqualTo(DeleteOutcome.BUSY);
        assertThat(runs).hasValue(MongoMessageRepository.DELETE_ATTEMPTS);
        verify(session, never()).commitTransaction();
    }

    @Test
    void aTransientErrorAtCommitAlsoRerunsTheTransaction() {
        doThrow(labelled(TRANSIENT)).doNothing().when(session).commitTransaction();

        assertThat(MongoMessageRepository.inTransaction(session, work())).isSameAs(deleted);
        assertThat(runs).hasValue(2);
    }

    @Test
    void anUnknownCommitResultRetriesTheCommitOnly() {
        doThrow(labelled(UNKNOWN)).doNothing().when(session).commitTransaction();

        assertThat(MongoMessageRepository.inTransaction(session, work())).isSameAs(deleted);
        assertThat(runs).hasValue(1);
        verify(session, times(2)).commitTransaction();
    }

    @Test
    void aCommitResultStillUnknownAfterItsRetriesAnswersBusy() {
        doThrow(labelled(UNKNOWN)).when(session).commitTransaction();

        assertThat(MongoMessageRepository.inTransaction(session, work()).outcome())
                .isEqualTo(DeleteOutcome.BUSY);
        assertThat(runs).hasValue(1);
        verify(session, times(MongoMessageRepository.COMMIT_ATTEMPTS)).commitTransaction();
    }

    @Test
    void anUnlabelledCommitFailureIsThrownWithoutRetry() {
        var failure = new MongoException("boom");
        doThrow(failure).when(session).commitTransaction();

        assertThatThrownBy(() -> MongoMessageRepository.inTransaction(session, work()))
                .isSameAs(failure);
        verify(session).commitTransaction();
        assertThat(runs).hasValue(1);
    }

    @Test
    void anUnlabelledMongoErrorAbortsAndIsThrown() {
        when(session.hasActiveTransaction()).thenReturn(true);
        var failure = new MongoException("boom");

        assertThatThrownBy(() -> MongoMessageRepository.inTransaction(session, () -> {
                    throw failure;
                }))
                .isSameAs(failure);
        verify(session).abortTransaction();
    }

    @Test
    void anyOtherFailureAbortsAndIsThrown() {
        when(session.hasActiveTransaction()).thenReturn(true);
        var failure = new IllegalStateException("not a member");

        assertThatThrownBy(() -> MongoMessageRepository.inTransaction(session, () -> {
                    throw failure;
                }))
                .isSameAs(failure);
        verify(session).abortTransaction();
        verify(session, never()).commitTransaction();
    }

    @Test
    void aFailingAbortDoesNotHideTheOriginalFailure() {
        when(session.hasActiveTransaction()).thenReturn(true);
        doThrow(new MongoException("abort failed")).when(session).abortTransaction();
        var failure = new MongoException("boom");

        assertThatThrownBy(() -> MongoMessageRepository.inTransaction(session, () -> {
                    throw failure;
                }))
                .isSameAs(failure);
    }

    @Test
    void noAbortWhenTheServerAlreadyEndedTheTransaction() {
        when(session.hasActiveTransaction()).thenReturn(false);
        doNothing().when(session).commitTransaction();
        Supplier<DeleteResult> work = () -> {
            throw new IllegalStateException("x");
        };

        assertThatThrownBy(() -> MongoMessageRepository.inTransaction(session, work))
                .isInstanceOf(IllegalStateException.class);
        verify(session, never()).abortTransaction();
    }
}
