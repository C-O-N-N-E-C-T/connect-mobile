package com.connect.mobile.ui.common

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween

/**
 * OSP-95: iOS tarzı sayfa geçişleri (Apple'ın varsayılan uygulamalarındaki gibi).
 * Ekranlar birbirinin üzerine kayar; geri dönüşte yön tersine çevrilir.
 */

/**
 * Yığın (push/pop) geçişi. [rank] ekranların derinliğini verir: derinlik artıyorsa yeni ekran sağdan gelir
 * (ileri), azalıyorsa soldan gelir (geri). Eski ekran hafifçe kayıp solar.
 */
fun <S> stackTransition(rank: (S) -> Int): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
    val forward = rank(targetState) >= rank(initialState)
    if (forward) {
        (slideInHorizontally(tween(350)) { it } + fadeIn(tween(300))) togetherWith
            (slideOutHorizontally(tween(350)) { -it / 3 } + fadeOut(tween(250)))
    } else {
        (slideInHorizontally(tween(350)) { -it / 3 } + fadeIn(tween(300))) togetherWith
            (slideOutHorizontally(tween(350)) { it } + fadeOut(tween(250)))
    }
}

/**
 * Pencere (modal) geçişi. [isModal] alttan açılan ekranları işaretler: onlar aşağıdan yukarı açılır ve
 * aşağı süzülerek kapanır (iOS sayfa sheet'i gibi). Modal kendi arasında geçerken hafif büyüme/solma kullanılır.
 */
fun <S> modalTransition(isModal: (S) -> Boolean): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
    val opening = isModal(targetState) && !isModal(initialState)
    val closing = !isModal(targetState) && isModal(initialState)
    when {
        // Açılan pencere eski ekranın ÜSTÜNE çıkar ve eski ekran olduğu yerde kalır; solması, arkadaki
        // ana ekran düğmelerinin pencere kaydırılırken yarı görünür kalmasına yol açıyordu.
        opening -> ((slideInVertically(tween(420)) { it } + fadeIn(tween(300))) togetherWith ExitTransition.None)
            .apply { targetContentZIndex = 1f }
        closing -> fadeIn(tween(300)) togetherWith (slideOutVertically(tween(380)) { it } + fadeOut(tween(300)))
        else -> (fadeIn(tween(280)) + scaleIn(initialScale = 0.96f)) togetherWith fadeOut(tween(200))
    }
}
