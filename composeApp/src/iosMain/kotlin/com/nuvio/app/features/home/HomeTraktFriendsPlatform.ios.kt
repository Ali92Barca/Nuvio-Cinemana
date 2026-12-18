package com.nuvio.app.features.home

internal actual suspend fun loadHomeTraktFriends(profileId: Int): List<HomeTraktFriend> = emptyList()

internal actual suspend fun loadTraktFriendLists(profileId: Int, slug: String): List<TraktFriendList>? = null
internal actual suspend fun loadTraktFriendListPage(profileId: Int, slug: String, listId: String, page: Int): TraktFriendListPage? = null

internal actual suspend fun loadTraktFriendPeople(profileId: Int, page: Int): List<TraktFriendPerson>? = null
