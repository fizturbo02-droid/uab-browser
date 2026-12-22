package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uab.profiles.ProfileAvatarIcon

fun ProfileAvatarIcon.toImageVector(): ImageVector =
  when (this) {
    ProfileAvatarIcon.PERSON -> Icons.Rounded.Person
    ProfileAvatarIcon.WORK -> Icons.Rounded.Work
    ProfileAvatarIcon.SHIELD -> Icons.Rounded.Shield
    ProfileAvatarIcon.BOLT -> Icons.Rounded.Bolt
    ProfileAvatarIcon.LAB -> Icons.Rounded.Science
    ProfileAvatarIcon.GLOBE -> Icons.Rounded.Public
  }

@Composable
fun ProfileAvatarBadge(
  colorHex: Long,
  icon: ProfileAvatarIcon,
  size: Dp = 40.dp,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .size(size)
      .clip(CircleShape)
      .background(Color(colorHex)),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon.toImageVector(),
      contentDescription = null,
      tint = Color.White,
      modifier = Modifier.padding(size * 0.22f),
    )
  }
}
