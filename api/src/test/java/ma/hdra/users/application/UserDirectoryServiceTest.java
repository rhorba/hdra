package ma.hdra.users.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import ma.hdra.users.domain.UserSummary;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class UserDirectoryServiceTest {

    record Write(String id, String name, String nameLower, String email, Instant at) {}

    static class FakeRepo implements UserRepository {
        final List<Write> writes = new ArrayList<>();
        final Set<String> ids = new HashSet<>();
        RuntimeException failure;
        String lastPrefix;
        String lastExclude;
        int lastLimit;

        @Override
        public void upsert(String id, String name, String nameLower, String email, Instant now) {
            if (failure != null) {
                throw failure;
            }
            writes.add(new Write(id, name, nameLower, email, now));
            ids.add(id);
        }

        @Override
        public Set<String> existing(Collection<String> asked) {
            var found = new HashSet<>(asked);
            found.retainAll(ids);
            return found;
        }

        final List<Collection<String>> nameQueries = new ArrayList<>();

        @Override
        public Map<String, String> namesOf(Collection<String> asked) {
            nameQueries.add(List.copyOf(asked));
            var names = new java.util.HashMap<String, String>();
            asked.stream().filter(ids::contains).forEach(id -> names.put(id, "name of " + id));
            return names;
        }

        @Override
        public List<UserSummary> searchByNamePrefix(String prefixLower, String excludeId, int limit) {
            lastPrefix = prefixLower;
            lastExclude = excludeId;
            lastLimit = limit;
            return List.of(new UserSummary("u-1", "Amina"));
        }
    }

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final FakeRepo repo = new FakeRepo();
    final MutableClock clock = new MutableClock();
    final UserDirectoryService service = new UserDirectoryService(repo, clock);

    static Jwt token(String sub, Map<String, Object> claims) {
        return token(b -> {
            if (sub != null) {
                b.subject(sub);
            }
            claims.forEach(b::claim);
        });
    }

    static Jwt token(Consumer<Jwt.Builder> customize) {
        var b = Jwt.withTokenValue("t").header("alg", "none").claim("iat", Instant.now());
        customize.accept(b);
        return b.build();
    }

    @Test
    void recordsNameLowerCaseNameAndEmail() {
        service.record(token("u-1", Map.of("name", "  Amina Test ", "email", "amina@hdra.local")));

        assertThat(repo.writes)
                .containsExactly(new Write("u-1", "Amina Test", "amina test", "amina@hdra.local", clock.now));
    }

    @Test
    void nameFallsBackToPreferredUsernameThenTheId() {
        service.record(token("u-1", Map.of("name", "  ", "preferred_username", "amina@hdra.local")));
        service.record(token("u-2", Map.of()));

        assertThat(repo.writes).extracting(Write::name).containsExactly("amina@hdra.local", "u-2");
        assertThat(repo.writes).extracting(Write::email).containsExactly(null, null);
    }

    @Test
    void longNamesAreCutAtACodePointBoundary() {
        var name = "a".repeat(UserDirectoryService.MAX_NAME - 1) + "😀😀";

        service.record(token("u-1", Map.of("name", name)));

        var stored = repo.writes.getFirst().name();
        assertThat(stored.codePointCount(0, stored.length())).isEqualTo(UserDirectoryService.MAX_NAME);
        assertThat(stored).endsWith("a😀");
    }

    @Test
    void aSubjectlessTokenIsIgnored() {
        service.record(token(null, Map.of("name", "Nobody")));
        service.record(token(" ", Map.of("name", "Nobody")));

        assertThat(repo.writes).isEmpty();
    }

    @Test
    void aRepeatWithinTheHourIsSkippedAndAChangeOrTheHourWritesAgain() {
        var amina = token("u-1", Map.of("name", "Amina", "email", "a@x"));
        service.record(amina);
        clock.now = clock.now.plus(Duration.ofMinutes(59));
        service.record(amina);
        assertThat(repo.writes).hasSize(1);

        service.record(token("u-1", Map.of("name", "Amina T", "email", "a@x")));
        service.record(token("u-1", Map.of("name", "Amina T", "email", "b@x")));
        assertThat(repo.writes).hasSize(3);

        clock.now = clock.now.plus(Duration.ofHours(1));
        service.record(token("u-1", Map.of("name", "Amina T", "email", "b@x")));
        assertThat(repo.writes).hasSize(4);
    }

    @Test
    void aFailedWriteIsSwallowedAndRetriedNextTime() {
        repo.failure = new IllegalStateException("mongo down");
        var amina = token("u-1", Map.of("name", "Amina"));

        assertThatCode(() -> service.record(amina)).doesNotThrowAnyException();
        repo.failure = null;
        service.record(amina);

        assertThat(repo.writes).hasSize(1);
    }

    @Test
    void theRememberedMapStartsOverAtItsCap() {
        for (int i = 0; i < UserDirectoryService.MAX_REMEMBERED; i++) {
            service.record(token("u-" + i, Map.of()));
        }
        service.record(token("u-0", Map.of())); // still remembered
        assertThat(repo.writes).hasSize(UserDirectoryService.MAX_REMEMBERED);

        service.record(token("u-new", Map.of())); // full: starts over
        service.record(token("u-1", Map.of())); // forgotten, written again
        assertThat(repo.writes).hasSize(UserDirectoryService.MAX_REMEMBERED + 2);
    }

    @Test
    void unknownListsIdsNobodySignedInAs() {
        service.record(token("u-1", Map.of()));

        assertThat(service.unknown(List.of("u-1", "u-2", "u-2", "u-3"))).containsExactly("u-2", "u-3");
        assertThat(service.unknown(List.of("u-1"))).isEmpty();
        assertThat(service.unknown(List.of())).isEmpty();
    }

    @Test
    void namesOfAsksOnceForDistinctIdsAndSkipsAnEmptyAsk() {
        service.record(token("u-1", Map.of()));

        assertThat(service.namesOf(List.of("u-1", "u-1", "u-2"))).isEqualTo(Map.of("u-1", "name of u-1"));
        assertThat(service.namesOf(List.of())).isEmpty();
        assertThat(repo.nameQueries).containsExactly(List.of("u-1", "u-2"));
    }

    @Test
    void searchTrimsAndLowerCasesAndPassesTheCaller() {
        assertThat(service.search("me", "  AMi ", 5)).containsExactly(new UserSummary("u-1", "Amina"));

        assertThat(repo.lastPrefix).isEqualTo("ami");
        assertThat(repo.lastExclude).isEqualTo("me");
        assertThat(repo.lastLimit).isEqualTo(5);
    }

    @Test
    void searchBounds() {
        assertThatCode(() -> service.search("me", "am", 1)).doesNotThrowAnyException();
        assertThatCode(() -> service.search("me", "a".repeat(64), 20)).doesNotThrowAnyException();
        assertThatCode(() -> service.search("me", "😀😀", 20)).doesNotThrowAnyException();

        for (var q : new String[] {null, "", " a ", "😀", "a".repeat(65)}) {
            assertThatThrownBy(() -> service.search("me", q, 20))
                    .isInstanceOf(UserSearchException.class)
                    .hasMessageContaining("q must be");
        }
        for (var limit : new int[] {0, -1, 21}) {
            assertThatThrownBy(() -> service.search("me", "am", limit))
                    .isInstanceOf(UserSearchException.class)
                    .hasMessageContaining("limit must be");
        }
        assertThat(repo.lastLimit).isEqualTo(20);
    }
}
