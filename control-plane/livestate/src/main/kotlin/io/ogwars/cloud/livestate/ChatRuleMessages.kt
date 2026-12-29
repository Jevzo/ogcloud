package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.node.v1.CapitalsCheck
import io.ogwars.cloud.contracts.node.v1.LinkCheck
import io.ogwars.cloud.contracts.node.v1.RepeatCheck
import io.ogwars.cloud.contracts.node.v1.WordCheck
import io.ogwars.cloud.domain.moderation.ChatCheck
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.contracts.node.v1.ChatRule as ChatRuleMessage

fun ChatRule.toProto(): ChatRuleMessage =
    ChatRuleMessage
        .newBuilder()
        .setRuleId(id.toString())
        .setPunishes(punishes)
        .apply {
            when (val check = check) {
                is ChatCheck.Words -> {
                    setWords(WordCheck.newBuilder().addAllWords(check.words))
                }

                is ChatCheck.Links -> {
                    setLinks(LinkCheck.newBuilder().addAllAllowed(check.allowed))
                }

                is ChatCheck.Repeats -> {
                    setRepeats(RepeatCheck.newBuilder().setSeconds(check.within.toSeconds().toInt()))
                }

                is ChatCheck.Capitals -> {
                    setCapitals(CapitalsCheck.newBuilder().setPercent(check.percent).setLetters(check.letters))
                }
            }
        }.build()
