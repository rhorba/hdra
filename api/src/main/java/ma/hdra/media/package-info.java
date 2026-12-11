/**
 * Media (story 4.1): members presign uploads straight to the S3-compatible store (ADR-8), with the type, size and
 * conversation bound into the URL and key, and get short-lived GET URLs to view them. Depends only on messaging's
 * public API: {@link ma.hdra.messaging.ConversationMembers} for membership; its {@link ma.hdra.messaging.MediaObjects}
 * SPI, implemented here, so an IMAGE send can check the stored object; and a second consumer group ({@code hdra-media})
 * on the stored-messages topic that makes thumbnails and reports READY or FAILED through
 * {@link ma.hdra.messaging.MediaProcessing}. CDN signed URLs come later.
 */
package ma.hdra.media;
