/**
 * Schema migrations for MongoDB (ADR-7): modules contribute {@link ma.hdra.shared.migration.Migration} beans, and
 * {@link ma.hdra.shared.migration.MigrationRunner} applies each one once, in id order, at startup.
 */
@org.springframework.modulith.NamedInterface("migration")
package ma.hdra.shared.migration;
