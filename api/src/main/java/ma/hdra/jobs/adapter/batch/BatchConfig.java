package ma.hdra.jobs.adapter.batch;

import java.util.List;
import org.springframework.batch.core.configuration.support.MongoDefaultBatchConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/**
 * Story 5.3: Spring Batch with its job repository in MongoDB ({@code BATCH_*} collections, created by M013, never by
 * Batch). Declaring this configuration turns Boot's Batch auto-configuration off; {@code spring.batch.job.enabled} is
 * false as well, so no job ever runs at startup.
 *
 * <p>The transaction manager is the jobs' own, not a context-wide {@code transactionManager}: no other module uses
 * Spring transactions (story 4.4 drives sessions itself), and a global one would change what {@code @Transactional}
 * means for them.
 *
 * <p>Batch gets its own {@link MongoTemplate} too: its execution contexts hold keys with dots ({@code batch.version}),
 * which Spring Data refuses unless the converter replaces them. That setting stays on Batch's template only, so no
 * other module's documents are written differently.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JobsProperties.class)
class BatchConfig extends MongoDefaultBatchConfiguration {

    /** What a dot in an execution context key is stored as (Spring Batch reference, MongoDB job repository). */
    static final String DOT_REPLACEMENT = "_._";

    private MongoTransactionManager transactionManager;
    private MongoOperations operations;

    @Bean
    MongoTransactionManager batchTransactionManager(MongoDatabaseFactory factory) {
        return new MongoTransactionManager(factory);
    }

    @Override
    protected MongoOperations getMongoOperations() {
        if (operations == null) {
            var factory = applicationContext.getBean(MongoDatabaseFactory.class);
            // The application's conversions, so java.time and the rest map exactly as in mongoTemplate.
            var conversions = applicationContext
                    .getBeanProvider(MongoCustomConversions.class)
                    .getIfAvailable(() -> new MongoCustomConversions(List.of()));
            var mappingContext = new MongoMappingContext();
            mappingContext.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
            mappingContext.afterPropertiesSet();
            var converter = new MappingMongoConverter(new DefaultDbRefResolver(factory), mappingContext);
            converter.setCustomConversions(conversions);
            converter.setMapKeyDotReplacement(DOT_REPLACEMENT);
            converter.afterPropertiesSet();
            operations = new MongoTemplate(factory, converter);
        }
        return operations;
    }

    @Override
    protected MongoTransactionManager getTransactionManager() {
        if (transactionManager == null) {
            transactionManager = applicationContext.getBean("batchTransactionManager", MongoTransactionManager.class);
        }
        return transactionManager;
    }
}
