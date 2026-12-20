/**
 * Story 5.3: nightly cleanup jobs on Spring Batch, with job metadata in MongoDB. {@code deletedMessagesJob} hard-deletes
 * messages deleted for everyone more than {@code hdra.jobs.deleted-retention} ago (DELETE events stay: sync needs
 * them); {@code orphanMediaJob} removes store objects older than {@code hdra.jobs.orphan-age} that no message points
 * at, full images and {@code {key}-thumb} thumbnails alike. Works only through messaging's
 * {@link ma.hdra.messaging.DeletedMessages} and {@link ma.hdra.messaging.MediaReferences} and media's
 * {@link ma.hdra.media.MediaInventory}.
 */
package ma.hdra.jobs;
