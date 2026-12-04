using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.Json;
using ClosedXML.Excel;
using Council.App.Chat;
using Council.Core.Models;
using Council.Execution.Tools;
using DocumentFormat.OpenXml;
using DocumentFormat.OpenXml.Packaging;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.Formats;
using SixLabors.ImageSharp.Formats.Bmp;
using SixLabors.ImageSharp.Formats.Gif;
using SixLabors.ImageSharp.Formats.Jpeg;
using SixLabors.ImageSharp.Formats.Png;
using SixLabors.ImageSharp.Formats.Tiff;
using SixLabors.ImageSharp.Formats.Webp;
using SixLabors.ImageSharp.PixelFormats;
using SixLabors.ImageSharp.Processing;
using UglyToad.PdfPig;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.DocumentLayoutAnalysis.TextExtractor;
using UglyToad.PdfPig.Fonts.Standard14Fonts;
using UglyToad.PdfPig.Writer;
using W = DocumentFormat.OpenXml.Wordprocessing;

namespace Council.App;

/// <summary>
/// Media studio: edits, converts and resizes images, video, audio and documents,
/// and creates images. Runs locally (ImageSharp, FFmpeg, OpenXml, PdfPig,
/// LibreOffice when installed); image creation uses the configured cloud or
/// local image model. Works the same whichever chat model (local or cloud)
/// calls it. Inputs are read from the user's own folders; every result is a
/// NEW file in the media output folder: originals are never changed or deleted.
/// </summary>
public sealed class MediaStudioTool : ITool
{
    private static readonly CultureInfo Invariant = CultureInfo.InvariantCulture;
    private readonly string _outputRoot;
    private readonly List<string> _inputRoots;
    private readonly Func<ImageGenerationClient?> _imageClient;

    public MediaStudioTool(string? workspaceRoot = null, IEnumerable<string>? extraInputRoots = null, Func<ImageGenerationClient?>? imageClient = null)
    {
        var profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var documents = Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
        var workspace = workspaceRoot
            ?? Environment.GetEnvironmentVariable("JARVIS_MEDIA_WORKSPACE")
            ?? Path.Combine(string.IsNullOrWhiteSpace(documents) ? AppContext.BaseDirectory : documents, "JARVIS Media");
        workspace = Path.GetFullPath(workspace);
        _outputRoot = Path.Combine(workspace, "Output");

        var roots = new List<string> { workspace };
        if (workspaceRoot is null)
        {
            foreach (var folder in new[]
                     {
                         Environment.SpecialFolder.Desktop, Environment.SpecialFolder.MyDocuments, Environment.SpecialFolder.MyPictures,
                         Environment.SpecialFolder.MyVideos, Environment.SpecialFolder.MyMusic
                     })
                roots.Add(Environment.GetFolderPath(folder));
            if (!string.IsNullOrWhiteSpace(profile))
                roots.Add(Path.Combine(profile, "Downloads"));
            roots.Add(Environment.GetEnvironmentVariable("OneDrive") ?? string.Empty);
            roots.Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "JARVIS", "Attachments"));
            roots.Add(Environment.GetEnvironmentVariable("JARVIS_OFFICE_WORKSPACE") ?? string.Empty);
            roots.AddRange((Environment.GetEnvironmentVariable("JARVIS_MEDIA_EXTRA_ROOTS") ?? string.Empty)
                .Split(';', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries));
        }
        if (extraInputRoots is not null)
            roots.AddRange(extraInputRoots);
        _inputRoots = roots.Where(root => !string.IsNullOrWhiteSpace(root))
            .Select(root => Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar) + Path.DirectorySeparatorChar)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
        _imageClient = imageClient ?? (() => ImageGenerationClient.FromEnvironment(out _));
    }

    public string OutputFolder => _outputRoot;

    public string Name => "media_studio";

    public string Description =>
        "Edit, convert and resize images, video, audio and documents, and create images. Every result is a NEW file " +
        "(full path returned); originals are never changed. 'path' is a full path of a file the user attached or named " +
        "(Desktop, Documents, Downloads, Pictures, Videos, Music, OneDrive or the JARVIS Media folder). Actions: " +
        "info(path); " +
        "image_resize(path, width?, height?, percent?, mode=fit|fill|stretch|pad, format?); " +
        "image_convert(path, format=png|jpg|webp|gif|bmp|tiff, quality?); " +
        "image_compress(path, quality? or max_kb?, format?); " +
        "image_crop(path, x,y,width,height OR aspect like 16:9); " +
        "image_rotate(path, degrees); image_flip(path, direction=horizontal|vertical); " +
        "image_adjust(path, brightness?, contrast?, saturation? (1=unchanged), grayscale?=true, blur?, sharpen?); " +
        "image_generate(prompt, aspect_ratio?, input? path to edit) — AI image creation/editing; " +
        "images_to_pdf(paths comma-separated); pdf_to_images(path, pages? like 1-3,5, dpi?); " +
        "pdf_merge(paths comma-separated); pdf_extract_pages(path, pages like 1-3,5); " +
        "doc_convert(path, format=pdf|docx|txt|md|html|csv|xlsx|odt|rtf|pptx) — Word/PowerPoint/Excel/PDF/text/Markdown/CSV; " +
        "docx_replace(path, find, replace); docx_append(path, content: JSON array of paragraphs or plain text); " +
        "video_convert(path, format=mp4|webm|mov|mkv|gif|mp3|m4a|wav|ogg); video_resize(path, height? or width? or preset=2160p|1080p|720p|480p|360p); " +
        "video_trim(path, start, end? or duration? as seconds or hh:mm:ss); video_compress(path, quality=high|medium|low or target_mb); " +
        "video_extract_audio(path, format?=mp3); video_thumbnail(path, time?); video_mute(path); video_speed(path, factor 0.25-4); " +
        "video_from_images(paths comma-separated, seconds_per_image?=3, width?=1920, height?=1080). " +
        "Video/audio need FFmpeg; some document conversions (to/from pptx, odt, rtf, Word to PDF) need LibreOffice.";

    public async Task<ToolResult> ExecuteAsync(Dictionary<string, string> arguments, CancellationToken cancellationToken = default)
    {
        var action = Arg(arguments, "action")?.Trim().ToLowerInvariant() ?? string.Empty;
        try
        {
            var message = action switch
            {
                "info" => await InfoAsync(arguments, cancellationToken),
                "image_resize" => await ImageResizeAsync(arguments, cancellationToken),
                "image_convert" => await ImageConvertAsync(arguments, cancellationToken),
                "image_compress" => await ImageCompressAsync(arguments, cancellationToken),
                "image_crop" => await ImageCropAsync(arguments, cancellationToken),
                "image_rotate" => await ImageTransformAsync(arguments, "rotated", image =>
                    image.Mutate(x => x.Rotate((float)Number(arguments, "degrees", 90))), cancellationToken),
                "image_flip" => await ImageTransformAsync(arguments, "flipped", image =>
                    image.Mutate(x => x.Flip((Arg(arguments, "direction") ?? "horizontal").StartsWith("v", StringComparison.OrdinalIgnoreCase)
                        ? FlipMode.Vertical : FlipMode.Horizontal)), cancellationToken),
                "image_adjust" => await ImageAdjustAsync(arguments, cancellationToken),
                "image_generate" => await ImageGenerateAsync(arguments, cancellationToken),
                "images_to_pdf" => await ImagesToPdfAsync(arguments, cancellationToken),
                "pdf_to_images" => await PdfToImagesAsync(arguments, cancellationToken),
                "pdf_merge" => await PdfMergeAsync(arguments, cancellationToken),
                "pdf_extract_pages" => await PdfExtractPagesAsync(arguments, cancellationToken),
                "doc_convert" => await DocConvertAsync(arguments, cancellationToken),
                "docx_replace" => await DocxReplaceAsync(arguments, cancellationToken),
                "docx_append" => await DocxAppendAsync(arguments, cancellationToken),
                "video_convert" => await VideoConvertAsync(arguments, cancellationToken),
                "video_resize" => await VideoResizeAsync(arguments, cancellationToken),
                "video_trim" => await VideoTrimAsync(arguments, cancellationToken),
                "video_compress" => await VideoCompressAsync(arguments, cancellationToken),
                "video_extract_audio" => await VideoExtractAudioAsync(arguments, cancellationToken),
                "video_thumbnail" => await VideoThumbnailAsync(arguments, cancellationToken),
                "video_mute" => await VideoSimpleAsync(arguments, "muted", ["-an", "-c:v", "copy"], cancellationToken),
                "video_speed" => await VideoSpeedAsync(arguments, cancellationToken),
                "video_from_images" => await VideoFromImagesAsync(arguments, cancellationToken),
                _ => throw new ArgumentException("Unknown action. " + Description)
            };
            return new ToolResult(true, message);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex) when (ex is ArgumentException or IOException or UnauthorizedAccessException or InvalidOperationException or
                                   UnknownImageFormatException or InvalidImageContentException or NotSupportedException or
                                   FormatException or JsonException or OpenXmlPackageException or System.ComponentModel.Win32Exception)
        {
            return new ToolResult(false, ex.Message);
        }
    }

    // ------------------------------------------------------------------ images

    private async Task<string> ImageResizeAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        using var image = await LoadImageAsync(input, ct);
        var (width, height) = (image.Width, image.Height);
        var percent = OptionalNumber(a, "percent");
        var targetWidth = (int)(OptionalNumber(a, "width") ?? 0);
        var targetHeight = (int)(OptionalNumber(a, "height") ?? 0);
        if (percent is > 0)
        {
            targetWidth = Math.Max(1, (int)Math.Round(width * percent.Value / 100));
            targetHeight = Math.Max(1, (int)Math.Round(height * percent.Value / 100));
        }
        if (targetWidth <= 0 && targetHeight <= 0)
            throw new ArgumentException("image_resize needs width, height or percent.");
        if (targetWidth > 16000 || targetHeight > 16000)
            throw new ArgumentException("The largest supported size is 16000 pixels per side.");

        var mode = (Arg(a, "mode") ?? "fit").ToLowerInvariant();
        if (targetWidth > 0 && targetHeight > 0)
        {
            image.Mutate(x => x.Resize(new ResizeOptions
            {
                Size = new Size(targetWidth, targetHeight),
                Mode = mode switch { "fill" or "crop" => ResizeMode.Crop, "stretch" => ResizeMode.Stretch, "pad" => ResizeMode.Pad, _ => ResizeMode.Max },
                PadColor = Color.White
            }));
        }
        else
        {
            image.Mutate(x => x.Resize(targetWidth, targetHeight));
        }
        var output = await SaveImageAsync(image, input, "resized", Arg(a, "format"), OptionalNumber(a, "quality"), ct);
        return $"Resized {width}×{height} → {image.Width}×{image.Height}. Saved: {output}";
    }

    private async Task<string> ImageConvertAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var format = Required(a, "format");
        using var image = await LoadImageAsync(input, ct);
        var output = await SaveImageAsync(image, input, "converted", format, OptionalNumber(a, "quality"), ct);
        return $"Converted {Path.GetFileName(input)} to {NormalizeImageFormat(format).ToUpperInvariant()} ({Kb(output)}). Saved: {output}";
    }

    private async Task<string> ImageCompressAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var originalKb = new FileInfo(input).Length / 1024;
        var format = Arg(a, "format") ?? (Path.GetExtension(input).Equals(".png", StringComparison.OrdinalIgnoreCase) ? "webp" : "jpg");
        format = NormalizeImageFormat(format);
        if (format is not ("jpg" or "webp"))
            format = "jpg";
        using var image = await LoadImageAsync(input, ct);
        var maxKb = OptionalNumber(a, "max_kb");
        if (maxKb is null)
        {
            var output = await SaveImageAsync(image, input, "compressed", format, OptionalNumber(a, "quality") ?? 75, ct);
            return $"Compressed {originalKb} KB → {Kb(output)}. Saved: {output}";
        }

        // Lower quality first, then shrink, until the file fits.
        var target = (long)(maxKb.Value * 1024);
        for (var attempt = 0; attempt < 12; attempt++)
        {
            foreach (var quality in new[] { 90, 80, 70, 60, 50, 40, 30 })
            {
                using var stream = new MemoryStream();
                await image.SaveAsync(stream, Encoder(format, quality), ct);
                if (stream.Length <= target)
                {
                    var output = NewOutputPath(input, "compressed", format);
                    await File.WriteAllBytesAsync(output, stream.ToArray(), ct);
                    return $"Compressed {originalKb} KB → {stream.Length / 1024} KB (quality {quality}, {image.Width}×{image.Height}). Saved: {output}";
                }
            }
            image.Mutate(x => x.Resize(Math.Max(1, image.Width * 4 / 5), 0));
        }
        throw new InvalidOperationException($"Couldn't get the image under {maxKb} KB.");
    }

    private async Task<string> ImageCropAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        using var image = await LoadImageAsync(input, ct);
        Rectangle area;
        var aspect = Arg(a, "aspect") ?? Arg(a, "aspect_ratio");
        if (!string.IsNullOrWhiteSpace(aspect))
        {
            var parts = aspect.Split(':', 'x', '/');
            if (parts.Length != 2 || !double.TryParse(parts[0], Invariant, out var aw) || !double.TryParse(parts[1], Invariant, out var ah) || aw <= 0 || ah <= 0)
                throw new ArgumentException("aspect must look like 16:9.");
            var targetRatio = aw / ah;
            var cropWidth = image.Width;
            var cropHeight = (int)Math.Round(cropWidth / targetRatio);
            if (cropHeight > image.Height)
            {
                cropHeight = image.Height;
                cropWidth = (int)Math.Round(cropHeight * targetRatio);
            }
            area = new Rectangle((image.Width - cropWidth) / 2, (image.Height - cropHeight) / 2, cropWidth, cropHeight);
        }
        else
        {
            area = new Rectangle((int)Number(a, "x", 0), (int)Number(a, "y", 0), (int)Number(a, "width", 0), (int)Number(a, "height", 0));
            if (area.Width <= 0 || area.Height <= 0)
                throw new ArgumentException("image_crop needs x, y, width and height, or aspect.");
            area.Intersect(new Rectangle(0, 0, image.Width, image.Height));
            if (area.Width <= 0 || area.Height <= 0)
                throw new ArgumentException("The crop area is outside the image.");
        }
        image.Mutate(x => x.Crop(area));
        var output = await SaveImageAsync(image, input, "cropped", Arg(a, "format"), OptionalNumber(a, "quality"), ct);
        return $"Cropped to {area.Width}×{area.Height}. Saved: {output}";
    }

    private async Task<string> ImageTransformAsync(Dictionary<string, string> a, string suffix, Action<Image> transform, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        using var image = await LoadImageAsync(input, ct);
        transform(image);
        var output = await SaveImageAsync(image, input, suffix, Arg(a, "format"), OptionalNumber(a, "quality"), ct);
        return $"Saved: {output}";
    }

    private Task<string> ImageAdjustAsync(Dictionary<string, string> a, CancellationToken ct) =>
        ImageTransformAsync(a, "edited", image => image.Mutate(x =>
        {
            if (OptionalNumber(a, "brightness") is { } brightness) x.Brightness((float)brightness);
            if (OptionalNumber(a, "contrast") is { } contrast) x.Contrast((float)contrast);
            if (OptionalNumber(a, "saturation") is { } saturation) x.Saturate((float)saturation);
            if (IsTrue(Arg(a, "grayscale"))) x.Grayscale();
            if (IsTrue(Arg(a, "sepia"))) x.Sepia();
            if (OptionalNumber(a, "blur") is > 0 and var blur) x.GaussianBlur((float)blur);
            if (OptionalNumber(a, "sharpen") is > 0 and var sharpen) x.GaussianSharpen((float)sharpen);
        }), ct);

    private async Task<string> ImageGenerateAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var prompt = Required(a, "prompt");
        var client = _imageClient() ?? throw new InvalidOperationException(
            "Image creation isn't configured. Set GEMINI_API_KEY or OPENAI_API_KEY, or JARVIS_IMAGE_PROVIDER=local with JARVIS_LOCAL_IMAGE_URL.");
        var inputs = new List<AIImage>();
        foreach (var path in SplitPaths(Arg(a, "input") ?? Arg(a, "path")))
        {
            var input = ResolveInput(path);
            using var image = await LoadImageAsync(input, ct);
            if (Math.Max(image.Width, image.Height) > 2048)
                image.Mutate(x => x.Resize(new ResizeOptions { Size = new Size(2048, 2048), Mode = ResizeMode.Max }));
            using var stream = new MemoryStream();
            await image.SaveAsPngAsync(stream, ct);
            inputs.Add(new AIImage(Path.GetFileName(input), "image/png", stream.ToArray()));
        }
        var result = await client.GenerateAsync(prompt, inputs, Arg(a, "aspect_ratio") ?? ImageRequestDetector.AspectRatioFor(prompt), ct);
        Directory.CreateDirectory(_outputRoot);
        var saved = new List<string>();
        foreach (var image in result.Images)
        {
            var extension = image.MimeType switch { "image/jpeg" => "jpg", "image/webp" => "webp", _ => "png" };
            var output = UniquePath(Path.Combine(_outputRoot, $"JARVIS_image_{DateTime.Now:yyyyMMdd_HHmmss}.{extension}"));
            await File.WriteAllBytesAsync(output, image.Data, ct);
            saved.Add(output);
        }
        return $"Created {saved.Count} image(s) with {client.ProviderName} ({client.Model}). Saved: {string.Join(", ", saved)}" +
               (string.IsNullOrWhiteSpace(result.Text) ? string.Empty : "\nModel note: " + result.Text);
    }

    // ------------------------------------------------------------------ PDFs

    private async Task<string> ImagesToPdfAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var inputs = SplitPaths(Required(a, "paths")).Select(ResolveInput).ToList();
        if (inputs.Count == 0)
            throw new ArgumentException("images_to_pdf needs paths.");
        var builder = new PdfDocumentBuilder();
        foreach (var input in inputs)
        {
            using var image = await LoadImageAsync(input, ct);
            if (Math.Max(image.Width, image.Height) > 2400)
                image.Mutate(x => x.Resize(new ResizeOptions { Size = new Size(2400, 2400), Mode = ResizeMode.Max }));
            image.Mutate(x => x.BackgroundColor(Color.White));
            using var jpeg = new MemoryStream();
            await image.SaveAsJpegAsync(jpeg, new JpegEncoder { Quality = 88 }, ct);
            const double pageWidth = 595; // A4 width in points
            var pageHeight = pageWidth * image.Height / image.Width;
            var page = builder.AddPage(pageWidth, pageHeight);
            page.AddJpeg(jpeg.ToArray(), new PdfRectangle(0, 0, pageWidth, pageHeight));
        }
        var output = NewOutputPath(inputs[0], inputs.Count > 1 ? "combined" : "document", "pdf");
        await File.WriteAllBytesAsync(output, builder.Build(), ct);
        return $"Made a {inputs.Count}-page PDF. Saved: {output}";
    }

    private async Task<string> PdfToImagesAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        if (!OperatingSystem.IsWindows() && !OperatingSystem.IsLinux() && !OperatingSystem.IsMacOS())
            throw new NotSupportedException("PDF rendering isn't supported on this system.");
        var input = ResolveInput(Required(a, "path"));
        int pageCount;
        using (var document = PdfDocument.Open(input))
            pageCount = document.NumberOfPages;
        var pages = ParsePages(Arg(a, "pages"), pageCount);
        if (pages.Count > 200)
            throw new ArgumentException("Choose at most 200 pages at a time.");
        var dpi = (int)Math.Clamp(Number(a, "dpi", 150), 50, 400);
        var format = NormalizeImageFormat(Arg(a, "format") ?? "png");
        var saved = new List<string>();
        var pdfBytes = await File.ReadAllBytesAsync(input, ct);
        foreach (var page in pages)
        {
            ct.ThrowIfCancellationRequested();
            using var pdfStream = new MemoryStream(pdfBytes);
            using var png = new MemoryStream();
#pragma warning disable CA1416 // PDFtoImage supports Windows, Linux and macOS
            PDFtoImage.Conversion.SavePng(png, pdfStream, page: page - 1, leaveOpen: true, options: new PDFtoImage.RenderOptions(Dpi: dpi));
#pragma warning restore CA1416
            png.Position = 0;
            using var image = await Image.LoadAsync(png, ct);
            saved.Add(await SaveImageAsync(image, input, $"page{page}", format, null, ct));
        }
        return $"Saved {saved.Count} page image(s): {string.Join(", ", saved)}";
    }

    private async Task<string> PdfMergeAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var inputs = SplitPaths(Required(a, "paths")).Select(ResolveInput).ToList();
        if (inputs.Count < 2)
            throw new ArgumentException("pdf_merge needs at least two PDF paths.");
        var files = new List<byte[]>();
        foreach (var input in inputs)
            files.Add(await File.ReadAllBytesAsync(input, ct));
        var output = NewOutputPath(inputs[0], "merged", "pdf");
        await File.WriteAllBytesAsync(output, PdfMerger.Merge(files), ct);
        return $"Merged {inputs.Count} PDFs. Saved: {output}";
    }

    private async Task<string> PdfExtractPagesAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var bytes = await File.ReadAllBytesAsync(input, ct);
        int pageCount;
        using (var document = PdfDocument.Open(bytes))
            pageCount = document.NumberOfPages;
        var pages = ParsePages(Required(a, "pages"), pageCount);
        var output = NewOutputPath(input, "pages", "pdf");
        await File.WriteAllBytesAsync(output, PdfMerger.Merge([bytes], [pages]), ct);
        return $"Extracted page(s) {string.Join(",", pages)}. Saved: {output}";
    }

    // ------------------------------------------------------------------ documents

    private async Task<string> DocConvertAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var target = Required(a, "format").Trim().TrimStart('.').ToLowerInvariant();
        if (target == "markdown") target = "md";
        if (target == "text") target = "txt";
        var source = Path.GetExtension(input).TrimStart('.').ToLowerInvariant();
        if (source == target)
            throw new ArgumentException("The file is already in that format.");

        // Built-in conversions (no extra software needed).
        switch (source, target)
        {
            case ("pdf", "txt" or "md"):
            {
                var text = ReadPdfText(input, markdown: target == "md");
                return await WriteTextAsync(input, target, text, ct);
            }
            case ("docx", "txt" or "md"):
                return await WriteTextAsync(input, target, ReadDocx(input, markdown: target == "md"), ct);
            case ("pptx", "txt" or "md"):
                return await WriteTextAsync(input, target, await AttachmentReader.ReadTextAsync(input, ct), ct);
            case ("xlsx" or "xlsm", "csv"):
                return await ExcelToCsvAsync(input, ct);
            case ("csv", "xlsx"):
                return await CsvToExcelAsync(input, ct);
            case ("txt" or "md", "docx"):
                return await TextToDocxAsync(input, await File.ReadAllTextAsync(input, ct), ct);
            case ("pdf", "docx") when FindLibreOffice() is null:
                return await TextToDocxAsync(input, ReadPdfText(input, markdown: true), ct,
                    note: " (text only — install LibreOffice to keep more layout)");
            case ("txt" or "md", "pdf") when FindLibreOffice() is null:
                return await TextToPdfAsync(input, await File.ReadAllTextAsync(input, ct), ct);
            case ("docx", "pdf") when FindLibreOffice() is null:
                return await TextToPdfAsync(input, ReadDocx(input, markdown: false), ct,
                    note: " (text only — install LibreOffice for an exact Word-to-PDF conversion)");
        }

        return await LibreOfficeConvertAsync(input, target, ct);
    }

    private async Task<string> DocxReplaceAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        RequireExtension(input, ".docx");
        var find = Required(a, "find");
        var replace = Arg(a, "replace") ?? string.Empty;
        var output = NewOutputPath(input, "edited", "docx");
        File.Copy(input, output);
        var count = 0;
        using (var document = WordprocessingDocument.Open(output, true))
        {
            var parts = new List<OpenXmlPartRootElement?> { document.MainDocumentPart?.Document };
            parts.AddRange(document.MainDocumentPart?.HeaderParts.Select(h => (OpenXmlPartRootElement?)h.Header) ?? []);
            parts.AddRange(document.MainDocumentPart?.FooterParts.Select(f => (OpenXmlPartRootElement?)f.Footer) ?? []);
            foreach (var root in parts.Where(p => p is not null))
            {
                foreach (var paragraph in root!.Descendants<W.Paragraph>())
                {
                    if (!paragraph.InnerText.Contains(find, StringComparison.Ordinal))
                        continue;
                    var texts = paragraph.Descendants<W.Text>().ToList();
                    var inRun = false;
                    foreach (var text in texts.Where(t => t.Text.Contains(find, StringComparison.Ordinal)))
                    {
                        count += CountOccurrences(text.Text, find);
                        text.Text = text.Text.Replace(find, replace, StringComparison.Ordinal);
                        text.Space = SpaceProcessingModeValues.Preserve;
                        inRun = true;
                    }
                    if (inRun || texts.Count == 0)
                        continue;
                    // The phrase spans formatting runs: merge the paragraph text into its first run.
                    var merged = paragraph.InnerText;
                    count += CountOccurrences(merged, find);
                    texts[0].Text = merged.Replace(find, replace, StringComparison.Ordinal);
                    texts[0].Space = SpaceProcessingModeValues.Preserve;
                    foreach (var extra in texts.Skip(1))
                        extra.Text = string.Empty;
                }
            }
            document.MainDocumentPart?.Document.Save();
        }
        await Task.CompletedTask;
        if (count == 0)
        {
            File.Delete(output);
            return $"\"{find}\" was not found in {Path.GetFileName(input)}; no file was created.";
        }
        return $"Replaced {count} occurrence(s). Saved: {output}";
    }

    private async Task<string> DocxAppendAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        RequireExtension(input, ".docx");
        var paragraphs = ParseParagraphs(Required(a, "content"));
        var output = NewOutputPath(input, "edited", "docx");
        File.Copy(input, output);
        using (var document = WordprocessingDocument.Open(output, true))
        {
            var body = document.MainDocumentPart?.Document.Body ?? throw new InvalidOperationException("The document has no body.");
            var sectionProperties = body.Elements<W.SectionProperties>().LastOrDefault();
            foreach (var paragraph in paragraphs.Select(MarkdownParagraph))
            {
                if (sectionProperties is not null)
                    body.InsertBefore(paragraph, sectionProperties);
                else
                    body.AppendChild(paragraph);
            }
            document.MainDocumentPart!.Document.Save();
        }
        await Task.CompletedTask;
        return $"Added {paragraphs.Count} paragraph(s). Saved: {output}";
    }

    private static string ReadPdfText(string path, bool markdown)
    {
        using var document = PdfDocument.Open(path);
        var builder = new StringBuilder();
        foreach (var page in document.GetPages())
        {
            builder.AppendLine(markdown ? $"## Page {page.Number}" : $"--- Page {page.Number} ---");
            builder.AppendLine();
            builder.AppendLine(ContentOrderTextExtractor.GetText(page).Trim());
            builder.AppendLine();
        }
        return builder.ToString();
    }

    private static string ReadDocx(string path, bool markdown)
    {
        using var document = WordprocessingDocument.Open(path, false);
        var body = document.MainDocumentPart?.Document.Body;
        if (body is null)
            return string.Empty;
        var builder = new StringBuilder();
        foreach (var paragraph in body.Descendants<W.Paragraph>())
        {
            var text = paragraph.InnerText;
            if (markdown)
            {
                var style = paragraph.ParagraphProperties?.ParagraphStyleId?.Val?.Value ?? string.Empty;
                if (style.StartsWith("Heading", StringComparison.OrdinalIgnoreCase) && int.TryParse(style[7..], out var level))
                    text = new string('#', Math.Clamp(level, 1, 6)) + " " + text;
                else if (style.Equals("Title", StringComparison.OrdinalIgnoreCase))
                    text = "# " + text;
                else if (paragraph.ParagraphProperties?.NumberingProperties is not null)
                    text = "- " + text;
            }
            builder.AppendLine(text);
            if (markdown)
                builder.AppendLine();
        }
        return builder.ToString();
    }

    private async Task<string> WriteTextAsync(string input, string extension, string text, CancellationToken ct)
    {
        var output = NewOutputPath(input, "converted", extension);
        await File.WriteAllTextAsync(output, text, Encoding.UTF8, ct);
        return $"Converted to {extension.ToUpperInvariant()} ({text.Length:N0} characters). Saved: {output}";
    }

    private async Task<string> TextToDocxAsync(string input, string text, CancellationToken ct, string note = "")
    {
        var output = NewOutputPath(input, "converted", "docx");
        using (var document = WordprocessingDocument.Create(output, WordprocessingDocumentType.Document))
        {
            var main = document.AddMainDocumentPart();
            main.Document = new W.Document(new W.Body());
            foreach (var paragraph in text.Replace("\r\n", "\n").Split('\n'))
                main.Document.Body!.AppendChild(MarkdownParagraph(paragraph));
            main.Document.Save();
        }
        await Task.CompletedTask;
        return $"Converted to Word{note}. Saved: {output}";
    }

    /// <summary>A Word paragraph from one line of Markdown: headings, bullets and **bold**.</summary>
    private static W.Paragraph MarkdownParagraph(string line)
    {
        var paragraph = new W.Paragraph();
        var text = line.TrimEnd();
        var size = 0;
        var heading = 0;
        while (heading < text.Length && heading < 6 && text[heading] == '#')
            heading++;
        if (heading > 0 && heading < text.Length && text[heading] == ' ')
        {
            text = text[(heading + 1)..];
            size = heading switch { 1 => 40, 2 => 32, 3 => 28, _ => 24 };
        }
        else
        {
            heading = 0;
            if (text.TrimStart().StartsWith("- ") || text.TrimStart().StartsWith("* "))
                text = "• " + text.TrimStart()[2..];
        }

        var segments = text.Split("**");
        for (var i = 0; i < segments.Length; i++)
        {
            if (segments[i].Length == 0)
                continue;
            var properties = new W.RunProperties();
            if (heading > 0 || i % 2 == 1)
                properties.Append(new W.Bold());
            if (size > 0)
                properties.Append(new W.FontSize { Val = size.ToString(Invariant) });
            paragraph.Append(new W.Run(properties, new W.Text(segments[i]) { Space = SpaceProcessingModeValues.Preserve }));
        }
        return paragraph;
    }

    private async Task<string> TextToPdfAsync(string input, string text, CancellationToken ct, string note = "")
    {
        var builder = new PdfDocumentBuilder();
        var font = builder.AddStandard14Font(Standard14Font.Helvetica);
        const double width = 595, height = 842, margin = 50, fontSize = 11, lineHeight = 15;
        const int charsPerLine = 92;
        var lines = new List<string>();
        foreach (var paragraph in text.Replace("\r\n", "\n").Split('\n'))
        {
            var clean = new string(paragraph.Select(c => c is >= ' ' and <= '~' or >= ' ' and <= 'ÿ' ? c : c == '\t' ? ' ' : '?').ToArray());
            if (clean.Length == 0)
            {
                lines.Add(string.Empty);
                continue;
            }
            while (clean.Length > charsPerLine)
            {
                var cut = clean.LastIndexOf(' ', charsPerLine);
                if (cut <= 0) cut = charsPerLine;
                lines.Add(clean[..cut]);
                clean = clean[cut..].TrimStart();
            }
            lines.Add(clean);
        }
        var perPage = (int)((height - 2 * margin) / lineHeight);
        for (var start = 0; start < Math.Max(1, lines.Count); start += perPage)
        {
            var page = builder.AddPage(width, height);
            var y = height - margin;
            foreach (var line in lines.Skip(start).Take(perPage))
            {
                if (line.Length > 0)
                    page.AddText(line, fontSize, new PdfPoint(margin, y), font);
                y -= lineHeight;
            }
        }
        var output = NewOutputPath(input, "converted", "pdf");
        await File.WriteAllBytesAsync(output, builder.Build(), ct);
        return $"Converted to PDF{note}. Saved: {output}";
    }

    private async Task<string> ExcelToCsvAsync(string input, CancellationToken ct)
    {
        using var workbook = new XLWorkbook(input);
        var saved = new List<string>();
        foreach (var sheet in workbook.Worksheets)
        {
            var builder = new StringBuilder();
            var used = sheet.RangeUsed();
            if (used is not null)
            {
                foreach (var row in used.Rows())
                    builder.AppendLine(string.Join(',', row.Cells().Select(cell => CsvEscape(cell.GetFormattedString()))));
            }
            var output = NewOutputPath(input, workbook.Worksheets.Count > 1 ? Safe(sheet.Name) : "converted", "csv");
            await File.WriteAllTextAsync(output, builder.ToString(), new UTF8Encoding(true), ct);
            saved.Add(output);
        }
        return $"Converted {saved.Count} sheet(s) to CSV. Saved: {string.Join(", ", saved)}";
    }

    private async Task<string> CsvToExcelAsync(string input, CancellationToken ct)
    {
        var lines = await File.ReadAllLinesAsync(input, ct);
        using var workbook = new XLWorkbook();
        var sheet = workbook.AddWorksheet("Sheet1");
        for (var r = 0; r < lines.Length; r++)
        {
            var cells = ParseCsvLine(lines[r]);
            for (var c = 0; c < cells.Count; c++)
            {
                var cell = sheet.Cell(r + 1, c + 1);
                if (double.TryParse(cells[c], NumberStyles.Float, Invariant, out var number))
                    cell.Value = number;
                else
                    cell.Value = cells[c];
            }
        }
        if (lines.Length > 0)
            sheet.Row(1).Style.Font.Bold = true;
        sheet.Columns().AdjustToContents();
        var output = NewOutputPath(input, "converted", "xlsx");
        workbook.SaveAs(output);
        return $"Converted {lines.Length:N0} rows to Excel. Saved: {output}";
    }

    private async Task<string> LibreOfficeConvertAsync(string input, string target, CancellationToken ct)
    {
        var soffice = FindLibreOffice() ?? throw new InvalidOperationException(
            $"Converting .{Path.GetExtension(input).TrimStart('.')} to .{target} needs LibreOffice (free). " +
            "Install it (winget install TheDocumentFoundation.LibreOffice) or set JARVIS_LIBREOFFICE_PATH, then try again.");
        var temp = Path.Combine(Path.GetTempPath(), "jarvis-convert-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(temp);
        try
        {
            await RunProcessAsync(soffice, ["--headless", "--norestore", "--convert-to", target, "--outdir", temp, input], TimeSpan.FromMinutes(4), ct);
            var produced = Directory.EnumerateFiles(temp).FirstOrDefault()
                ?? throw new InvalidOperationException("LibreOffice didn't produce a file. The conversion may not be supported.");
            var output = NewOutputPath(input, "converted", Path.GetExtension(produced).TrimStart('.'));
            File.Move(produced, output);
            return $"Converted with LibreOffice. Saved: {output}";
        }
        finally
        {
            try { Directory.Delete(temp, recursive: true); } catch (IOException) { }
        }
    }

    // ------------------------------------------------------------------ video and audio (FFmpeg)

    private async Task<string> VideoConvertAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var format = Required(a, "format").Trim().TrimStart('.').ToLowerInvariant();
        string[] args = format switch
        {
            "mp4" or "mov" => ["-c:v", "libx264", "-preset", "medium", "-crf", "21", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart"],
            "mkv" => ["-c:v", "libx264", "-crf", "21", "-c:a", "aac"],
            "webm" => ["-c:v", "libvpx-vp9", "-crf", "32", "-b:v", "0", "-c:a", "libopus"],
            "gif" => ["-vf", "fps=12,scale='min(640,iw)':-2:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse", "-loop", "0"],
            "mp3" => ["-vn", "-c:a", "libmp3lame", "-q:a", "2"],
            "m4a" => ["-vn", "-c:a", "aac", "-b:a", "192k"],
            "wav" => ["-vn", "-c:a", "pcm_s16le"],
            "ogg" => ["-vn", "-c:a", "libopus", "-b:a", "128k"],
            _ => throw new ArgumentException("format must be mp4, webm, mov, mkv, gif, mp3, m4a, wav or ogg.")
        };
        var output = NewOutputPath(input, "converted", format);
        await RunFfmpegAsync(["-i", input, .. args, output], ct);
        return $"Converted to {format.ToUpperInvariant()} ({Kb(output)}). Saved: {output}";
    }

    private async Task<string> VideoResizeAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var preset = (Arg(a, "preset") ?? string.Empty).ToLowerInvariant().TrimEnd('p');
        var height = (int)(OptionalNumber(a, "height") ?? (int.TryParse(preset, out var p) ? p : 0));
        var width = (int)(OptionalNumber(a, "width") ?? 0);
        if (preset == "4k") height = 2160;
        if (height <= 0 && width <= 0)
            throw new ArgumentException("video_resize needs height, width or preset (1080p, 720p, 480p…).");
        var scale = height > 0 ? $"scale=-2:{height}" : $"scale={width}:-2";
        var output = NewOutputPath(input, height > 0 ? height + "p" : width + "w", "mp4");
        await RunFfmpegAsync(["-i", input, "-vf", scale, "-c:v", "libx264", "-crf", "22", "-preset", "medium", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", output], ct);
        return $"Resized video ({Kb(output)}). Saved: {output}";
    }

    private async Task<string> VideoTrimAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var start = ParseTime(Arg(a, "start") ?? "0");
        var end = Arg(a, "end") is { } e ? ParseTime(e) : (double?)null;
        var duration = Arg(a, "duration") is { } d ? ParseTime(d) : end is not null ? end - start : null;
        if (duration is <= 0)
            throw new ArgumentException("The end must be after the start.");
        var args = new List<string> { "-ss", start.ToString("0.###", Invariant), "-i", input };
        if (duration is not null)
            args.AddRange(["-t", duration.Value.ToString("0.###", Invariant)]);
        var extension = Path.GetExtension(input).TrimStart('.').ToLowerInvariant();
        var audioOnly = extension is "mp3" or "m4a" or "wav" or "ogg" or "flac" or "aac";
        if (audioOnly)
            args.AddRange(["-vn"]);
        else
        {
            args.AddRange(["-c:v", "libx264", "-crf", "20", "-preset", "medium", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart"]);
            extension = "mp4";
        }
        var output = NewOutputPath(input, "trimmed", extension);
        args.Add(output);
        await RunFfmpegAsync(args, ct);
        return $"Trimmed from {start:0.#}s{(duration is null ? " to the end" : $" for {duration:0.#}s")}. Saved: {output}";
    }

    private async Task<string> VideoCompressAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var originalKb = new FileInfo(input).Length / 1024;
        var output = NewOutputPath(input, "compressed", "mp4");
        if (OptionalNumber(a, "target_mb") is > 0 and var targetMb)
        {
            var seconds = await ProbeDurationAsync(input, ct) ?? throw new InvalidOperationException("Couldn't read the video's length.");
            var totalKbps = targetMb * 8192 / seconds * 0.95;
            var videoKbps = Math.Max(150, totalKbps - 128);
            await RunFfmpegAsync(["-i", input, "-c:v", "libx264", "-b:v", $"{videoKbps:0}k", "-maxrate", $"{videoKbps * 1.5:0}k",
                "-bufsize", $"{videoKbps * 2:0}k", "-preset", "medium", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", output], ct);
        }
        else
        {
            var crf = (Arg(a, "quality") ?? "medium").ToLowerInvariant() switch { "high" => "23", "low" => "32", _ => "28" };
            await RunFfmpegAsync(["-i", input, "-c:v", "libx264", "-crf", crf, "-preset", "slow", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", output], ct);
        }
        return $"Compressed {originalKb / 1024.0:0.0} MB → {new FileInfo(output).Length / 1048576.0:0.0} MB. Saved: {output}";
    }

    private async Task<string> VideoExtractAudioAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var copy = new Dictionary<string, string>(a, StringComparer.OrdinalIgnoreCase) { ["format"] = Arg(a, "format") ?? "mp3" };
        return await VideoConvertAsync(copy, ct);
    }

    private async Task<string> VideoThumbnailAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var time = ParseTime(Arg(a, "time") ?? "1");
        var output = NewOutputPath(input, $"frame{time:0}s", NormalizeImageFormat(Arg(a, "format") ?? "jpg"));
        await RunFfmpegAsync(["-ss", time.ToString("0.###", Invariant), "-i", input, "-frames:v", "1", "-q:v", "2", output], ct);
        return $"Saved frame at {time:0.#}s: {output}";
    }

    private async Task<string> VideoSimpleAsync(Dictionary<string, string> a, string suffix, string[] args, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var output = NewOutputPath(input, suffix, Path.GetExtension(input).TrimStart('.'));
        await RunFfmpegAsync(["-i", input, .. args, output], ct);
        return $"Saved: {output}";
    }

    private async Task<string> VideoSpeedAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var factor = Number(a, "factor", 2);
        if (factor is < 0.25 or > 4)
            throw new ArgumentException("factor must be between 0.25 and 4.");
        var tempo = new List<string>();
        var remaining = factor;
        while (remaining > 2) { tempo.Add("atempo=2.0"); remaining /= 2; }
        while (remaining < 0.5) { tempo.Add("atempo=0.5"); remaining /= 0.5; }
        tempo.Add("atempo=" + remaining.ToString("0.####", Invariant));
        var output = NewOutputPath(input, $"x{factor:0.##}", "mp4");
        var video = $"[0:v]setpts=PTS/{factor.ToString("0.####", Invariant)}[v]";
        if (await HasAudioAsync(input, ct))
        {
            await RunFfmpegAsync(["-i", input, "-filter_complex", $"{video};[0:a]{string.Join(',', tempo)}[a]",
                "-map", "[v]", "-map", "[a]", "-c:v", "libx264", "-crf", "21", "-pix_fmt", "yuv420p", "-c:a", "aac", output], ct);
        }
        else
        {
            await RunFfmpegAsync(["-i", input, "-filter_complex", video, "-map", "[v]",
                "-c:v", "libx264", "-crf", "21", "-pix_fmt", "yuv420p", output], ct);
        }
        return $"Changed speed ×{factor:0.##}. Saved: {output}";
    }

    private async Task<string> VideoFromImagesAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var inputs = SplitPaths(Required(a, "paths")).Select(ResolveInput).ToList();
        if (inputs.Count == 0)
            throw new ArgumentException("video_from_images needs image paths.");
        var seconds = Math.Clamp(Number(a, "seconds_per_image", 3), 0.2, 60);
        var width = (int)Math.Clamp(Number(a, "width", 1920), 160, 3840) / 2 * 2;
        var height = (int)Math.Clamp(Number(a, "height", 1080), 160, 3840) / 2 * 2;
        var list = Path.Combine(Path.GetTempPath(), "jarvis-slides-" + Guid.NewGuid().ToString("N") + ".txt");
        var builder = new StringBuilder();
        foreach (var input in inputs)
        {
            builder.Append("file '").Append(input.Replace("'", "'\\''")).AppendLine("'");
            builder.Append("duration ").AppendLine(seconds.ToString("0.###", Invariant));
        }
        builder.Append("file '").Append(inputs[^1].Replace("'", "'\\''")).AppendLine("'");
        await File.WriteAllTextAsync(list, builder.ToString(), ct);
        try
        {
            var output = NewOutputPath(inputs[0], "slideshow", "mp4");
            await RunFfmpegAsync(["-f", "concat", "-safe", "0", "-i", list,
                "-vf", $"scale={width}:{height}:force_original_aspect_ratio=decrease,pad={width}:{height}:(ow-iw)/2:(oh-ih)/2:color=black,format=yuv420p",
                "-r", "30", "-c:v", "libx264", "-crf", "20", "-movflags", "+faststart", output], ct);
            return $"Made a {inputs.Count * seconds:0.#}-second video from {inputs.Count} image(s). Saved: {output}";
        }
        finally
        {
            File.Delete(list);
        }
    }

    private async Task<string> InfoAsync(Dictionary<string, string> a, CancellationToken ct)
    {
        var input = ResolveInput(Required(a, "path"));
        var info = new FileInfo(input);
        var builder = new StringBuilder().Append(info.Name).Append(" · ").Append(Kb(input));
        var extension = info.Extension.ToLowerInvariant();
        if (AttachmentReader.IsImage(input))
        {
            var image = await Image.IdentifyAsync(input, ct);
            builder.Append(" · ").Append(image.Width).Append('×').Append(image.Height).Append(" px · ").Append(image.Metadata.DecodedImageFormat?.Name);
        }
        else if (extension == ".pdf")
        {
            using var document = PdfDocument.Open(input);
            builder.Append(" · ").Append(document.NumberOfPages).Append(" page(s)");
        }
        else if (FindTool("ffprobe") is { } ffprobe)
        {
            var json = await RunProcessAsync(ffprobe, ["-v", "error", "-show_entries",
                "format=duration,bit_rate:stream=codec_type,codec_name,width,height,r_frame_rate,sample_rate,channels", "-of", "json", input],
                TimeSpan.FromMinutes(1), ct);
            builder.AppendLine().Append(json.Trim());
        }
        return builder.ToString();
    }

    private async Task<double?> ProbeDurationAsync(string input, CancellationToken ct)
    {
        var ffprobe = FindTool("ffprobe");
        if (ffprobe is null)
            return null;
        var text = await RunProcessAsync(ffprobe, ["-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", input], TimeSpan.FromMinutes(1), ct);
        return double.TryParse(text.Trim(), NumberStyles.Float, Invariant, out var seconds) ? seconds : null;
    }

    private async Task<bool> HasAudioAsync(string input, CancellationToken ct)
    {
        var ffprobe = FindTool("ffprobe");
        if (ffprobe is null)
            return true;
        var text = await RunProcessAsync(ffprobe, ["-v", "error", "-select_streams", "a", "-show_entries", "stream=index", "-of", "csv=p=0", input],
            TimeSpan.FromMinutes(1), ct);
        return !string.IsNullOrWhiteSpace(text);
    }

    private Task RunFfmpegAsync(IEnumerable<string> args, CancellationToken ct)
    {
        var ffmpeg = FindTool("ffmpeg") ?? throw new InvalidOperationException(
            "Video and audio editing needs FFmpeg (free). Install it with: winget install Gyan.FFmpeg — or set JARVIS_FFMPEG_PATH — then restart JARVIS.");
        return RunProcessAsync(ffmpeg, ["-hide_banner", "-nostdin", "-y", .. args], TimeSpan.FromMinutes(30), ct);
    }

    private static async Task<string> RunProcessAsync(string fileName, IEnumerable<string> args, TimeSpan timeout, CancellationToken ct)
    {
        var start = new ProcessStartInfo(fileName)
        {
            UseShellExecute = false,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            CreateNoWindow = true
        };
        foreach (var arg in args)
            start.ArgumentList.Add(arg);
        using var process = Process.Start(start) ?? throw new InvalidOperationException("Couldn't start " + Path.GetFileName(fileName));
        var stdout = process.StandardOutput.ReadToEndAsync(ct);
        var stderr = process.StandardError.ReadToEndAsync(ct);
        using var timeoutSource = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeoutSource.CancelAfter(timeout);
        try
        {
            await process.WaitForExitAsync(timeoutSource.Token);
        }
        catch (OperationCanceledException)
        {
            try { process.Kill(entireProcessTree: true); } catch (InvalidOperationException) { }
            if (ct.IsCancellationRequested)
                throw;
            throw new InvalidOperationException(Path.GetFileName(fileName) + " took too long and was stopped.");
        }
        var error = await stderr;
        if (process.ExitCode != 0)
        {
            var lastLines = string.Join('\n', error.Split('\n', StringSplitOptions.RemoveEmptyEntries).TakeLast(4));
            throw new InvalidOperationException($"{Path.GetFileNameWithoutExtension(fileName)} failed: {lastLines}");
        }
        return await stdout;
    }

    private static string? FindTool(string name)
    {
        var configured = Environment.GetEnvironmentVariable(name == "ffmpeg" ? "JARVIS_FFMPEG_PATH" : "JARVIS_FFPROBE_PATH");
        if (!string.IsNullOrWhiteSpace(configured) && File.Exists(configured))
            return configured;
        if (name == "ffprobe" && Environment.GetEnvironmentVariable("JARVIS_FFMPEG_PATH") is { Length: > 0 } ffmpegPath)
        {
            var sibling = Path.Combine(Path.GetDirectoryName(ffmpegPath) ?? string.Empty, OperatingSystem.IsWindows() ? "ffprobe.exe" : "ffprobe");
            if (File.Exists(sibling))
                return sibling;
        }
        var exe = OperatingSystem.IsWindows() ? name + ".exe" : name;
        var candidates = (Environment.GetEnvironmentVariable("PATH") ?? string.Empty)
            .Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries)
            .Select(dir => Path.Combine(dir.Trim('"'), exe))
            .Append(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Microsoft", "WinGet", "Links", exe));
        return candidates.FirstOrDefault(File.Exists);
    }

    private static string? FindLibreOffice()
    {
        var configured = Environment.GetEnvironmentVariable("JARVIS_LIBREOFFICE_PATH");
        if (!string.IsNullOrWhiteSpace(configured) && File.Exists(configured))
            return configured;
        var candidates = new List<string>
        {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "LibreOffice", "program", "soffice.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), "LibreOffice", "program", "soffice.exe")
        };
        candidates.AddRange((Environment.GetEnvironmentVariable("PATH") ?? string.Empty)
            .Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries)
            .SelectMany(dir => new[] { Path.Combine(dir, "soffice.exe"), Path.Combine(dir, "soffice"), Path.Combine(dir, "libreoffice") }));
        return candidates.FirstOrDefault(path => !string.IsNullOrWhiteSpace(path) && File.Exists(path));
    }

    // ------------------------------------------------------------------ helpers

    private static async Task<Image> LoadImageAsync(string path, CancellationToken ct)
    {
        var image = await Image.LoadAsync(path, ct);
        image.Mutate(x => x.AutoOrient());
        return image;
    }

    private async Task<string> SaveImageAsync(Image image, string input, string suffix, string? format, double? quality, CancellationToken ct)
    {
        var extension = NormalizeImageFormat(format ?? Path.GetExtension(input).TrimStart('.'));
        if (extension is "jpg" or "bmp")
            image.Mutate(x => x.BackgroundColor(Color.White));
        var output = NewOutputPath(input, suffix, extension);
        await image.SaveAsync(output, Encoder(extension, (int)Math.Clamp(quality ?? 90, 1, 100)), ct);
        return output;
    }

    private static string NormalizeImageFormat(string format) => format.Trim().TrimStart('.').ToLowerInvariant() switch
    {
        "jpeg" or "jpg" or "jfif" => "jpg",
        "png" => "png",
        "webp" => "webp",
        "gif" => "gif",
        "bmp" => "bmp",
        "tif" or "tiff" => "tiff",
        "heic" or "heif" or "avif" => throw new NotSupportedException("Saving as HEIC/AVIF isn't supported; use jpg, png or webp."),
        var other => throw new ArgumentException($"Unsupported image format '{other}'. Use png, jpg, webp, gif, bmp or tiff.")
    };

    private static IImageEncoder Encoder(string format, int quality) => format switch
    {
        "jpg" => new JpegEncoder { Quality = quality },
        "webp" => new WebpEncoder { Quality = quality },
        "gif" => new GifEncoder(),
        "bmp" => new BmpEncoder(),
        "tiff" => new TiffEncoder(),
        _ => new PngEncoder { CompressionLevel = PngCompressionLevel.BestCompression }
    };

    /// <summary>Only files in the user's own folders can be read.</summary>
    private string ResolveInput(string path)
    {
        if (string.IsNullOrWhiteSpace(path))
            throw new ArgumentException("A file path is required.");
        var trimmed = path.Trim().Trim('"');
        var full = Path.IsPathRooted(trimmed) ? Path.GetFullPath(trimmed) : Path.GetFullPath(Path.Combine(_outputRoot, "..", trimmed));
        if (!_inputRoots.Any(root => full.StartsWith(root, StringComparison.OrdinalIgnoreCase)))
            throw new UnauthorizedAccessException("JARVIS can only open files in your Desktop, Documents, Downloads, Pictures, Videos, Music, OneDrive or JARVIS Media folders: " + full);
        if (!File.Exists(full))
            throw new FileNotFoundException("File not found: " + full);
        return full;
    }

    private string NewOutputPath(string input, string suffix, string extension)
    {
        Directory.CreateDirectory(_outputRoot);
        var stem = Safe(Path.GetFileNameWithoutExtension(input));
        if (stem.Length > 60) stem = stem[..60];
        return UniquePath(Path.Combine(_outputRoot, $"{stem}_{suffix}.{extension.TrimStart('.')}"));
    }

    private static string UniquePath(string path)
    {
        if (!File.Exists(path))
            return path;
        var directory = Path.GetDirectoryName(path)!;
        var stem = Path.GetFileNameWithoutExtension(path);
        var extension = Path.GetExtension(path);
        for (var i = 2; ; i++)
        {
            var candidate = Path.Combine(directory, $"{stem}_{i}{extension}");
            if (!File.Exists(candidate))
                return candidate;
        }
    }

    private static string Safe(string name) =>
        new(name.Select(c => Path.GetInvalidFileNameChars().Contains(c) || c is '/' or '\\' or ':' ? '_' : c).ToArray());

    private static string Kb(string path)
    {
        var bytes = new FileInfo(path).Length;
        return bytes >= 1048576 ? $"{bytes / 1048576.0:0.0} MB" : $"{Math.Max(1, bytes / 1024)} KB";
    }

    private static List<int> ParsePages(string? spec, int pageCount)
    {
        if (string.IsNullOrWhiteSpace(spec) || spec.Trim().Equals("all", StringComparison.OrdinalIgnoreCase))
            return Enumerable.Range(1, pageCount).ToList();
        var pages = new List<int>();
        foreach (var part in spec.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            var range = part.Split('-', StringSplitOptions.TrimEntries);
            if (range.Length == 2 && int.TryParse(range[0], out var from) && int.TryParse(range[1], out var to))
                pages.AddRange(Enumerable.Range(Math.Min(from, to), Math.Abs(to - from) + 1));
            else if (int.TryParse(part, out var single))
                pages.Add(single);
            else
                throw new ArgumentException("pages must look like 1-3,5.");
        }
        var invalid = pages.FirstOrDefault(page => page < 1 || page > pageCount);
        if (invalid != 0)
            throw new ArgumentException($"Page {invalid} doesn't exist (the PDF has {pageCount} pages).");
        return pages.Distinct().ToList();
    }

    private static double ParseTime(string value)
    {
        value = value.Trim();
        if (double.TryParse(value.TrimEnd('s'), NumberStyles.Float, Invariant, out var seconds))
            return seconds;
        if (TimeSpan.TryParse(value.Count(c => c == ':') == 1 ? "00:" + value : value, Invariant, out var time))
            return time.TotalSeconds;
        throw new ArgumentException($"Couldn't read the time '{value}'. Use seconds (75) or mm:ss / hh:mm:ss.");
    }

    private static List<string> SplitPaths(string? value)
    {
        if (string.IsNullOrWhiteSpace(value))
            return [];
        var trimmed = value.Trim();
        if (trimmed.StartsWith('['))
            return JsonSerializer.Deserialize<List<string>>(trimmed) ?? [];
        var separator = trimmed.Contains('\n') ? '\n' : trimmed.Contains('|') ? '|' : trimmed.Contains(';') ? ';' : ',';
        return trimmed.Split(separator, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Select(p => p.Trim('"')).ToList();
    }

    private static List<string> ParseParagraphs(string content)
    {
        var trimmed = content.Trim();
        if (trimmed.StartsWith('['))
            return JsonSerializer.Deserialize<List<string>>(trimmed) ?? [];
        return trimmed.Replace("\r\n", "\n").Split('\n').ToList();
    }

    private static List<string> ParseCsvLine(string line)
    {
        var cells = new List<string>();
        var current = new StringBuilder();
        var quoted = false;
        for (var i = 0; i < line.Length; i++)
        {
            var c = line[i];
            if (quoted)
            {
                if (c == '"' && i + 1 < line.Length && line[i + 1] == '"') { current.Append('"'); i++; }
                else if (c == '"') quoted = false;
                else current.Append(c);
            }
            else if (c == '"') quoted = true;
            else if (c == ',') { cells.Add(current.ToString()); current.Clear(); }
            else current.Append(c);
        }
        cells.Add(current.ToString());
        return cells;
    }

    private static string CsvEscape(string value) =>
        value.IndexOfAny([',', '"', '\n', '\r']) >= 0 ? "\"" + value.Replace("\"", "\"\"") + "\"" : value;

    private static int CountOccurrences(string text, string find)
    {
        var count = 0;
        for (var index = text.IndexOf(find, StringComparison.Ordinal); index >= 0; index = text.IndexOf(find, index + find.Length, StringComparison.Ordinal))
            count++;
        return count;
    }

    private static void RequireExtension(string path, string extension)
    {
        if (!Path.GetExtension(path).Equals(extension, StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException($"This action works on {extension} files. Convert the file first with doc_convert.");
    }

    private static string? Arg(Dictionary<string, string> a, string key) =>
        a.TryGetValue(key, out var value) && !string.IsNullOrWhiteSpace(value) ? value : null;

    private static string Required(Dictionary<string, string> a, string key) =>
        Arg(a, key) ?? throw new ArgumentException($"Missing required argument: {key}.");

    private static double? OptionalNumber(Dictionary<string, string> a, string key) =>
        Arg(a, key) is { } text && double.TryParse(text.Trim().TrimEnd('%', 'x', 'X'), NumberStyles.Float, Invariant, out var value) ? value : null;

    private static double Number(Dictionary<string, string> a, string key, double fallback) => OptionalNumber(a, key) ?? fallback;

    private static bool IsTrue(string? value) => value is not null && (value.Equals("true", StringComparison.OrdinalIgnoreCase) || value == "1" || value.Equals("yes", StringComparison.OrdinalIgnoreCase));
}
