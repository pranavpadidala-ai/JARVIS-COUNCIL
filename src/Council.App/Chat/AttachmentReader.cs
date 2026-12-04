using System.Text;
using ClosedXML.Excel;
using DocumentFormat.OpenXml.Packaging;
using UglyToad.PdfPig;
using UglyToad.PdfPig.DocumentLayoutAnalysis.TextExtractor;

namespace Council.App.Chat;

/// <summary>
/// Reads files attached to a desktop chat message: text and code, PDFs,
/// Word, PowerPoint and Excel. Images are handled separately (vision model).
/// Everything is read locally; nothing is uploaded except the extracted text
/// that goes to the configured chat provider with the message.
/// </summary>
public static class AttachmentReader
{
    private static readonly HashSet<string> ImageExtensions =
        new(StringComparer.OrdinalIgnoreCase) { ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".webp", ".tif", ".tiff" };

    private static readonly HashSet<string> MediaExtensions =
        new(StringComparer.OrdinalIgnoreCase) { ".mp3", ".wav", ".m4a", ".ogg", ".flac", ".mp4", ".mov", ".avi", ".mkv", ".webm" };

    public static bool IsImage(string path) => ImageExtensions.Contains(Path.GetExtension(path));

    public static string ImageMimeType(string path) => Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".png" => "image/png",
        ".gif" => "image/gif",
        ".bmp" => "image/bmp",
        ".webp" => "image/webp",
        ".tif" or ".tiff" => "image/tiff",
        _ => "image/jpeg"
    };

    /// <summary>Extracts readable text from a non-image attachment.</summary>
    public static async Task<string> ReadTextAsync(string path, CancellationToken cancellationToken = default)
    {
        var extension = Path.GetExtension(path).ToLowerInvariant();
        if (MediaExtensions.Contains(extension))
            return "(Audio and video files can't be read on the desktop yet. Use the phone app with Gemini for those.)";

        return extension switch
        {
            ".pdf" => await Task.Run(() => ReadPdf(path), cancellationToken),
            ".docx" => await Task.Run(() => ReadWord(path), cancellationToken),
            ".pptx" => await Task.Run(() => ReadPowerPoint(path), cancellationToken),
            ".xlsx" or ".xlsm" => await Task.Run(() => ReadExcel(path), cancellationToken),
            _ => await ReadPlainTextAsync(path, cancellationToken)
        };
    }

    private static async Task<string> ReadPlainTextAsync(string path, CancellationToken cancellationToken)
    {
        var bytes = await File.ReadAllBytesAsync(path, cancellationToken);
        if (bytes.AsSpan(0, Math.Min(bytes.Length, 8000)).IndexOf((byte)0) >= 0)
            return "(This file type can't be read as text. Supported: text, code, CSV, JSON, PDF, Word, PowerPoint, Excel and images.)";
        return Encoding.UTF8.GetString(bytes);
    }

    private static string ReadPdf(string path)
    {
        using var document = PdfDocument.Open(path);
        var builder = new StringBuilder();
        foreach (var page in document.GetPages())
        {
            builder.Append("--- Page ").Append(page.Number).AppendLine(" ---");
            builder.AppendLine(ContentOrderTextExtractor.GetText(page));
        }
        var text = builder.ToString();
        return string.IsNullOrWhiteSpace(text.Replace("--- Page", string.Empty))
            ? "(This PDF has no selectable text — it may be scanned. Attach page screenshots as images instead.)"
            : text;
    }

    private static string ReadWord(string path)
    {
        using var document = WordprocessingDocument.Open(path, false);
        var body = document.MainDocumentPart?.Document?.Body;
        if (body is null)
            return string.Empty;
        return string.Join(Environment.NewLine,
            body.Descendants<DocumentFormat.OpenXml.Wordprocessing.Paragraph>().Select(paragraph => paragraph.InnerText));
    }

    private static string ReadPowerPoint(string path)
    {
        using var document = PresentationDocument.Open(path, false);
        var builder = new StringBuilder();
        var slideIds = document.PresentationPart?.Presentation?.SlideIdList?.Elements<DocumentFormat.OpenXml.Presentation.SlideId>() ?? [];
        var number = 0;
        foreach (var slideId in slideIds)
        {
            number++;
            if (slideId.RelationshipId?.Value is not { } relationshipId ||
                document.PresentationPart!.GetPartById(relationshipId) is not SlidePart slide)
                continue;
            builder.Append("--- Slide ").Append(number).AppendLine(" ---");
            foreach (var paragraph in slide.Slide.Descendants<DocumentFormat.OpenXml.Drawing.Paragraph>())
                builder.AppendLine(paragraph.InnerText);
        }
        return builder.ToString();
    }

    private static string ReadExcel(string path)
    {
        using var workbook = new XLWorkbook(path);
        var builder = new StringBuilder();
        foreach (var sheet in workbook.Worksheets)
        {
            builder.Append("--- Sheet: ").Append(sheet.Name).AppendLine(" ---");
            var used = sheet.RangeUsed();
            if (used is null)
                continue;
            foreach (var row in used.Rows())
                builder.AppendLine(string.Join('\t', row.Cells().Select(cell => cell.GetFormattedString())));
        }
        return builder.ToString();
    }
}
