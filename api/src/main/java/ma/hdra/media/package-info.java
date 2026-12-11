/**
 * Media (story 4.1): members presign uploads straight to the S3-compatible store (ADR-8), with the type, size and
 * conversation bound into the URL and key, and get short-lived GET URLs to view them. Depends only on messaging's public
 * {@link ma.hdra.messaging.ConversationMembers} for membership, and implements its {@link ma.hdra.messaging.MediaObjects}
 * SPI so an IMAGE send can check the stored object. Thumbnails and CDN signed URLs come later.
 */
package ma.hdra.media;
