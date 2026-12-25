package com.cairnapp.cairnreader.features.subscriptions

import com.cairnapp.cairnreader.models.SubscriptionType
import com.cairnapp.cairnreader.models.UnifiedSubscription

class SubscriptionListModel {
    enum class Kind {
        /** Ordinary RSS/Atom feeds. */
        RSS,

        /** Feeds of social accounts (RSS subscriptions tagged with the account). */
        SOCIAL,
        NEWSLETTERS,
        ;

        fun includes(subscription: UnifiedSubscription): Boolean = when (this) {
            RSS -> subscription.type == SubscriptionType.RSS && subscription.rssData?.social == null
            SOCIAL -> subscription.type == SubscriptionType.RSS && subscription.rssData?.social != null
            NEWSLETTERS -> subscription.type == SubscriptionType.EMAIL
        }
    }
}
