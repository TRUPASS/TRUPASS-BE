package com.trupass.core.domain.document.service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * A4 문서를 위에서 아래로 적는다. 장이 넘치면 새 장으로 잇는다. 글꼴(나눔고딕, OFL)은 쓴 글자만 문서에 넣는다.
 *
 * <p>글꼴에 없는 글자가 있으면 PDFBox가 예외를 던지므로 적기 전에 바꾼다. 악센트는 떼고(é → e), 그래도 없으면 {@code ?}로 적는다.
 */
final class PdfSheet implements AutoCloseable {
  private static final byte[] REGULAR = font("NanumGothic-Regular.ttf");
  private static final byte[] BOLD = font("NanumGothic-Bold.ttf");

  private static final float MARGIN = 56;
  private static final float LABEL_WIDTH = 110;
  private static final float LINE_SPACING = 1.5f;
  private static final Color INK = new Color(0x1F, 0x29, 0x37);
  private static final Color MUTED = new Color(0x6B, 0x72, 0x80);
  private static final Color RULE = new Color(0xD1, 0xD5, 0xDB);
  private static final Color WARNING = new Color(0xB9, 0x1C, 0x1C);

  private final PDDocument document = new PDDocument();
  private final PDFont regular;
  private final PDFont bold;
  private PDPageContentStream content;
  private float y;

  PdfSheet(String title) {
    try {
      regular = PDType0Font.load(document, new RandomAccessReadBuffer(REGULAR), true, false);
      bold = PDType0Font.load(document, new RandomAccessReadBuffer(BOLD), true, false);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    document.getDocumentInformation().setTitle(title);
    document.getDocumentInformation().setProducer("Trupass");
  }

  /** 새 장을 열고 제목을 적는다. */
  void page(String title) {
    newPage();
    line("Trupass", bold, 11, MUTED, MARGIN);
    y -= 6;
    line(title, bold, 20, INK, MARGIN);
    y -= 4;
    rule();
  }

  void warning(String text) {
    paragraph(text, bold, 10, WARNING);
    y -= 6;
  }

  void section(String title) {
    y -= 10;
    line(title, bold, 12, INK, MARGIN);
    y -= 2;
  }

  /** 이름과 값 한 줄. 값이 길면 값 칸 안에서 줄을 바꾼다. */
  void row(String label, String value) {
    row(label, value, regular);
  }

  void strongRow(String label, String value) {
    row(label, value, bold);
  }

  void rule() {
    ensure(12);
    draw(c -> {
      c.setStrokingColor(RULE);
      c.moveTo(MARGIN, y);
      c.lineTo(PDRectangle.A4.getWidth() - MARGIN, y);
      c.stroke();
    });
    y -= 12;
  }

  void note(String text) {
    paragraph(text, regular, 9, MUTED);
  }

  byte[] toBytes() {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try {
      closePage();
      document.save(out);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out.toByteArray();
  }

  @Override
  public void close() {
    try {
      closePage();
      document.close();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void row(String label, String value, PDFont font) {
    float size = 10.5f;
    float left = MARGIN + LABEL_WIDTH;
    List<String> lines = wrap(clean(value, font), font, size, right() - left);
    ensure(size * LINE_SPACING);
    text(clean(label, regular), regular, size, MUTED, MARGIN);
    for (String line : lines) {
      line(line, font, size, INK, left);
    }
    y -= 3;
  }

  private void paragraph(String text, PDFont font, float size, Color color) {
    for (String line : wrap(clean(text, font), font, size, right() - MARGIN)) {
      line(line, font, size, color, MARGIN);
    }
  }

  private void line(String text, PDFont font, float size, Color color, float x) {
    ensure(size * LINE_SPACING);
    text(clean(text, font), font, size, color, x);
    y -= size * LINE_SPACING;
  }

  private void text(String text, PDFont font, float size, Color color, float x) {
    draw(c -> {
      c.beginText();
      c.setFont(font, size);
      c.setNonStrokingColor(color);
      c.newLineAtOffset(x, y - size);
      c.showText(text);
      c.endText();
    });
  }

  private static float right() {
    return PDRectangle.A4.getWidth() - MARGIN;
  }

  private void ensure(float height) {
    if (y - height < MARGIN) {
      newPage();
    }
  }

  private void newPage() {
    try {
      closePage();
      PDPage page = new PDPage(PDRectangle.A4);
      document.addPage(page);
      content = new PDPageContentStream(document, page);
      y = PDRectangle.A4.getHeight() - MARGIN;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void closePage() throws IOException {
    if (content != null) {
      content.close();
      content = null;
    }
  }

  private void draw(Drawing drawing) {
    try {
      drawing.on(content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 폭에 맞게 줄을 나눈다. 띄어쓰기에서 나누고, 한 낱말이 폭보다 길면 글자에서 나눈다. */
  private static List<String> wrap(String text, PDFont font, float size, float width) {
    List<String> lines = new ArrayList<>();
    String rest = text;
    while (width(rest, font, size) > width) {
      int end = rest.offsetByCodePoints(0, 1);
      while (end < rest.length()
          && width(rest.substring(0, rest.offsetByCodePoints(end, 1)), font, size) <= width) {
        end = rest.offsetByCodePoints(end, 1);
      }
      int space = rest.lastIndexOf(' ', end);
      int cut = space > 0 ? space : end;
      lines.add(rest.substring(0, cut).stripTrailing());
      rest = rest.substring(cut).stripLeading();
    }
    lines.add(rest);
    return lines;
  }

  private static float width(String text, PDFont font, float size) {
    try {
      return font.getStringWidth(text) / 1000 * size;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String clean(String text, PDFont font) {
    StringBuilder out = new StringBuilder(text.length());
    text.codePoints()
        .forEach(cp -> {
          String c = Character.isWhitespace(cp) ? " " : Character.toString(cp);
          out.append(canShow(c, font) ? c : replacement(c, font));
        });
    return out.toString();
  }

  private static String replacement(String c, PDFont font) {
    String plain = Normalizer.normalize(c, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
    return !plain.isEmpty() && canShow(plain, font) ? plain : "?";
  }

  private static boolean canShow(String text, PDFont font) {
    try {
      font.encode(text);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static byte[] font(String name) {
    try (InputStream in = PdfSheet.class.getResourceAsStream("/fonts/" + name)) {
      if (in == null) {
        throw new IllegalStateException("font is not on the classpath: " + name);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private interface Drawing {
    void on(PDPageContentStream content) throws IOException;
  }
}
