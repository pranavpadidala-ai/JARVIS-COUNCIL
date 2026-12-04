---
name: media-studio
description: Edit, convert, resize and create images, video, audio and documents with the media_studio tool. Works the same for local (Ollama) and cloud (Gemini/OpenAI) models.
triggers: resize, convert, compress, crop, rotate, flip, image, photo, picture, png, jpg, jpeg, webp, video, mp4, gif, trim, cut, clip, audio, mp3, extract audio, thumbnail, slideshow, pdf, merge pdf, split pdf, word, docx, excel, xlsx, csv, powerpoint, pptx, markdown, document, file size, smaller, wallpaper, generate image, create image, edit image, brightness, grayscale, black and white
---
# Media studio

Use the `media_studio` tool for every media or document change. Never claim a file was
created unless the tool result says "Saved:". Always give the user the saved path(s).

## Rules
- Inputs are full paths. Attached files appear as `=== File: name (path: C:\...) ===`; use that exact path.
- Results are always NEW files in the JARVIS Media\Output folder. Originals are never changed or deleted.
- Pick sensible defaults instead of asking, then mention them (e.g. "I used 1080p").
- Do one call per file. For many files, batch calls in one `tool_calls` response.
- If the tool says FFmpeg or LibreOffice is missing, tell the user the exact install command it gives.

## Picking the action
| The user says | Call |
|---|---|
| "resize to 1080 wide", "make it 50%" | image_resize (width / height / percent) |
| "make it 1920x1080", "fit in a square" | image_resize width+height, mode=fill (crop) or pad (bars) |
| "convert to png/jpg/webp" | image_convert format |
| "make it smaller", "under 200 KB", "compress for WhatsApp" | image_compress max_kb (or quality) |
| "crop to 16:9", "square crop" | image_crop aspect |
| "rotate", "flip", "mirror" | image_rotate degrees / image_flip direction |
| "brighter", "more contrast", "black and white", "blur", "sharpen" | image_adjust (1 = unchanged, 1.2 = 20% more) |
| "draw…", "create an image…", "remove the background", "change the sky", "add a hat" | image_generate prompt (+ input path to edit) |
| "turn these photos into a PDF" | images_to_pdf paths |
| "PDF pages to images" | pdf_to_images path pages? |
| "merge PDFs" / "only pages 2-4" | pdf_merge paths / pdf_extract_pages pages |
| "Word to PDF", "PDF to Word", "Excel to CSV", "Markdown to Word" | doc_convert format |
| "replace X with Y in this document" | docx_replace find replace |
| "add a conclusion to this document" | write the text yourself, then docx_append content |
| "convert video to mp4 / gif / mp3" | video_convert format |
| "720p", "make the video smaller", "under 25 MB" | video_resize preset / video_compress target_mb |
| "cut from 0:30 to 1:10" | video_trim start end |
| "get the audio" | video_extract_audio |
| "screenshot at 12 seconds" | video_thumbnail time |
| "remove sound", "speed up 2x" | video_mute / video_speed factor |
| "make a video from these photos" | video_from_images paths seconds_per_image |
| "how big is it / what resolution" | info |

## Examples (copy the shape exactly; every argument is a string)
{"type":"tool_call","name":"media_studio","arguments":{"action":"image_resize","path":"C:\\Users\\me\\Pictures\\cat.jpg","width":"1080"}}
{"type":"tool_call","name":"media_studio","arguments":{"action":"image_compress","path":"C:\\Users\\me\\Pictures\\cat.jpg","max_kb":"200"}}
{"type":"tool_call","name":"media_studio","arguments":{"action":"doc_convert","path":"C:\\Users\\me\\Documents\\report.docx","format":"pdf"}}
{"type":"tool_call","name":"media_studio","arguments":{"action":"video_trim","path":"C:\\Users\\me\\Videos\\trip.mp4","start":"0:30","end":"1:10"}}
{"type":"tool_calls","calls":[{"name":"media_studio","arguments":{"action":"image_convert","path":"C:\\a.png","format":"jpg"}},{"name":"media_studio","arguments":{"action":"image_convert","path":"C:\\b.png","format":"jpg"}}]}
{"type":"tool_call","name":"media_studio","arguments":{"action":"image_generate","prompt":"a watercolor of Mumbai skyline at sunset","aspect_ratio":"16:9"}}

## Creating content
- For new documents, write the content yourself, then use office_workspace create_document / create_presentation / create_workbook, or docx_append.
- For images, write a vivid, specific prompt (subject, style, lighting, composition, text to include).
- Video generation from a text prompt is not available; offer a slideshow (video_from_images) from created or supplied images instead.
- Respect copyright, privacy and consent; don't make deceptive images of real people.
