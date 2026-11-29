-- A feed published by a social account (an ActivityPub server such as Mastodon,
-- or Bluesky). Set once when the feed is created; NULL for ordinary feeds.
-- social_platform is the server software's NodeInfo name or 'bluesky';
-- social_handle is '@user@host' ('@handle' for Bluesky, NULL when unknown).
ALTER TABLE feeds ADD COLUMN social_platform TEXT;
ALTER TABLE feeds ADD COLUMN social_handle TEXT;
