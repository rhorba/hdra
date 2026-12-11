/**
 * Media (story 4.1): members presign uploads straight to the S3-compatible store (ADR-8), with the type, size and
 * conversation bound into the URL and key. Depends only on messaging's public {@link ma.hdra.messaging.ConversationMembers}
 * for membership. Thumbnails and CDN signed URLs come later.
 */
package ma.hdra.media;
