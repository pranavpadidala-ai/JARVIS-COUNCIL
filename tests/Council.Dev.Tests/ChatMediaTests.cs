using ClosedXML.Excel;
using Council.App.Chat;

namespace Council.Dev.Tests;

public sealed class ChatMediaTests
{
    [Theory]
    [InlineData("draw a cat wearing sunglasses", true)]
    [InlineData("Create an image of a sunset over Goa", true)]
    [InlineData("can you make a logo for my bakery", true)]
    [InlineData("Generate a phone wallpaper with mountains", true)]
    [InlineData("how do I draw a cat?", false)]
    [InlineData("write a prompt for an image of a dog", false)]
    [InlineData("create a python script that resizes images", false)]
    [InlineData("summarise this pdf", false)]
    public void LooksLikeImageRequest_detects_picture_requests(string prompt, bool expected) =>
        Assert.Equal(expected, ImageRequestDetector.LooksLikeImageRequest(prompt));

    [Theory]
    [InlineData("make it blue", true)]
    [InlineData("now add a hat", true)]
    [InlineData("what is the capital of France", false)]
    public void LooksLikeImageEdit_detects_follow_up_edits(string prompt, bool expected) =>
        Assert.Equal(expected, ImageRequestDetector.LooksLikeImageEdit(prompt));

    [Theory]
    [InlineData("a 16:9 landscape of Kerala", "16:9")]
    [InlineData("phone wallpaper of stars", "9:16")]
    [InlineData("a logo for JARVIS", "1:1")]
    [InlineData("a cat", null)]
    public void AspectRatioFor_reads_the_requested_shape(string prompt, string? expected) =>
        Assert.Equal(expected, ImageRequestDetector.AspectRatioFor(prompt));

    [Fact]
    public async Task AttachmentReader_reads_text_and_excel_files()
    {
        var directory = Path.Combine(Path.GetTempPath(), "jarvis-attachments-tests", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(directory);
        try
        {
            var textPath = Path.Combine(directory, "notes.md");
            await File.WriteAllTextAsync(textPath, "# Notes\nBuy milk");
            Assert.Contains("Buy milk", await AttachmentReader.ReadTextAsync(textPath));

            var excelPath = Path.Combine(directory, "budget.xlsx");
            using (var workbook = new XLWorkbook())
            {
                var sheet = workbook.AddWorksheet("Budget");
                sheet.Cell(1, 1).Value = "Item";
                sheet.Cell(1, 2).Value = "Cost";
                sheet.Cell(2, 1).Value = "Rent";
                sheet.Cell(2, 2).Value = 15000;
                workbook.SaveAs(excelPath);
            }
            var excel = await AttachmentReader.ReadTextAsync(excelPath);
            Assert.Contains("Sheet: Budget", excel);
            Assert.Contains("Rent\t15000", excel);

            var binaryPath = Path.Combine(directory, "blob.bin");
            await File.WriteAllBytesAsync(binaryPath, [1, 0, 2, 0, 3]);
            Assert.Contains("can't be read", await AttachmentReader.ReadTextAsync(binaryPath));

            Assert.True(AttachmentReader.IsImage("photo.JPG"));
            Assert.False(AttachmentReader.IsImage("report.pdf"));
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public void Thread_context_mentions_attachments_and_created_images()
    {
        var thread = new ChatThread();
        thread.Messages.Add(new ChatThreadMessage { Role = "user", Content = "what's in this?", Attachments = [Path.Combine("C:", "docs", "plan.pdf")] });
        thread.Messages.Add(new ChatThreadMessage { Role = "assistant", Content = "", Images = [Path.Combine("C:", "pics", "JARVIS_1.png")] });

        var messages = thread.ToAIMessages().ToList();

        Assert.Contains("[Attached: plan.pdf]", messages[0].Content);
        Assert.Contains("JARVIS_1.png", messages[1].Content);
    }
}
