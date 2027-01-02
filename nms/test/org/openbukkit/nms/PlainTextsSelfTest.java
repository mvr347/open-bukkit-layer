// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;

/** The header and footer a plugin sends leave the channel byte for byte as Mojang's codec writes them. */
final class PlainTextsSelfTest {
    private PlainTextsSelfTest() {}

    private static final String[] LETTERS = {"", "a", "Online: 12 / 100", "§aäöü ☃ 😀", "\0 \ud800", "x".repeat(300)};

    static void run() {
        List<Component> plain = new ArrayList<>();
        // Every set of fields a compound can have: their order on the wire hangs on it.
        for (int fields = 0; fields < 3 * 3 * 3 * 3 * 3 * 3 * 2; fields++) {
            MutableComponent text = Component.literal("t").setStyle(style(fields / 2));
            plain.add(fields % 2 == 0 ? text : text.append(Component.literal("more")));
        }
        Random random = new Random(3005);
        for (int i = 0; i < 500; i++) {
            plain.add(text(random, 0, false));
        }
        List<Component> others = new ArrayList<>(List.of(
                Component.translatable("key.jump"),
                Component.literal("a").append(Component.keybind("key.jump")),
                Component.literal("a").withStyle(s -> s.withInsertion("b")),
                Component.literal("a").withStyle(s -> s.withShadowColor(5)),
                Component.literal("a").withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/a"))),
                Component.literal("a")
                        .withStyle(s -> s.withHoverEvent(new HoverEvent.ShowText(Component.literal("b"))))));
        for (Component text : plain) {
            check(PlainTexts.tag(text) != null, "a plain text needs no codec: " + text);
        }
        for (Component text : others) {
            check(PlainTexts.tag(text) == null, "the codec writes " + text);
        }
        for (int i = 0; i < 100; i++) {
            others.add(text(random, 0, true));
        }
        plain.addAll(others);

        UUID player = UUID.randomUUID();
        TapChannel c = TapCloseSelfTest.play(50, player);
        List<byte[]> sent = new ArrayList<>();
        c.pipeline().addBefore("encoder", "selftest-bytes", new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                sent.add(ByteBufUtil.getBytes((ByteBuf) msg));
                ((ByteBuf) msg).release();
                promise.setSuccess();
            }
        });
        for (int i = 0; i < plain.size(); i++) {
            var packet = new ClientboundTabListPacket(plain.get(i), plain.get(random.nextInt(plain.size())));
            byte[] codec = Nms.encode(packet);
            sent.clear();
            boolean ok = c.writeAndFlush(packet).awaitUninterruptibly(5000);
            check(
                    ok && codec != null && sent.size() == 1 && Arrays.equals(codec, sent.get(0)),
                    "a header and footer leave as the codec writes them: " + packet);
        }
        sent.clear();
        var failed = c.writeAndFlush(new ClientboundTabListPacket(Component.literal("a"), null));
        check(
                failed.awaitUninterruptibly(5000) && !failed.isSuccess() && sent.isEmpty(),
                "a footer that is null fails as before");
        Nms.quit(player, null);
        Nms.awaitCloses();
    }

    /** One of the 3^6 sets of a colour and the decorations. */
    private static Style style(int set) {
        Boolean[] is = {null, true, false};
        Style style = Style.EMPTY;
        int color = set % 3;
        if (color > 0) {
            style = style.withColor(color == 1 ? TextColor.GOLD : TextColor.fromRgb(0x0012ab));
        }
        return style.withBold(is[set / 3 % 3])
                .withItalic(is[set / 9 % 3])
                .withUnderlined(is[set / 27 % 3])
                .withStrikethrough(is[set / 81 % 3])
                .withObfuscated(is[set / 243 % 3]);
    }

    private static Component text(Random random, int depth, boolean any) {
        MutableComponent text = any && random.nextInt(6) == 0
                ? Component.translatable("key.jump", "a")
                : Component.literal(LETTERS[random.nextInt(LETTERS.length)]);
        text.setStyle(style(random.nextBoolean() ? 0 : random.nextInt(729)));
        for (int i = depth > 4 ? 0 : random.nextInt(4); i > 0; i--) {
            text.append(text(random, depth + 1, any));
        }
        return text;
    }
}
