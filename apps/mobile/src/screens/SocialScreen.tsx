import React, { useState } from 'react';
import { SubscriptionListScreen } from '../components/SubscriptionListScreen';
import { AddLinkModal } from '../components/AddLinkModal';
import { IconButton } from '../components/common/IconButton';
import { UnifiedSubscription, isSocialSubscription } from '@cairn/shared';

const getSocialSubtitle = (s: UnifiedSubscription): string | undefined =>
  s.rss_data?.social?.handle || s.rss_data?.feed_url;

/** Followed social accounts (Mastodon and other fediverse servers, Bluesky). */
export const SocialScreen: React.FC = () => {
  const [modalVisible, setModalVisible] = useState(false);
  const [reloadKey, setReloadKey] = useState(0);

  return (
    <>
      <SubscriptionListScreen
        title="Social"
        filter={isSocialSubscription}
        getSubtitle={getSocialSubtitle}
        headerActions={
          <IconButton icon="add" onPress={() => setModalVisible(true)} size={24} accessibilityLabel="Add account" />
        }
        emptyMessage="No social accounts yet"
        reloadKey={reloadKey}
      />
      <AddLinkModal
        mode="feed"
        visible={modalVisible}
        onClose={() => setModalVisible(false)}
        onSuccess={() => setReloadKey((k) => k + 1)}
      />
    </>
  );
};
