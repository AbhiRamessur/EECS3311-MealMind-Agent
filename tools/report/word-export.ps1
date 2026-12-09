param([string]$Html, [string]$Docx, [string]$Pdf)
# Opens the generated HTML in Word, embeds the images, fits images and tables to an A4 page, then saves .docx and .pdf.
$ErrorActionPreference = 'Stop'
$word = New-Object -ComObject Word.Application
$word.Visible = $false
$word.DisplayAlerts = 0
try {
    $doc = $word.Documents.Open($Html, $false, $true)
    $doc.PageSetup.PaperSize = 7          # wdPaperA4
    $doc.PageSetup.TopMargin = 54
    $doc.PageSetup.BottomMargin = 54
    $doc.PageSetup.LeftMargin = 54
    $doc.PageSetup.RightMargin = 54
    $usable = $doc.PageSetup.PageWidth - $doc.PageSetup.LeftMargin - $doc.PageSetup.RightMargin
    foreach ($shape in $doc.InlineShapes) {
        if ($shape.LinkFormat -ne $null) {
            $shape.LinkFormat.SavePictureWithDocument = $true
            $shape.LinkFormat.BreakLink()
        }
    }
    foreach ($shape in $doc.InlineShapes) {
        $shape.LockAspectRatio = -1
        # Screenshots (alt text "Screenshot ...") always fill the usable width so terminal text stays readable.
        if ($shape.AlternativeText -like 'Screenshot*' -or $shape.Width -gt $usable) { $shape.Width = $usable }
        if ($shape.Height -gt 640) { $shape.Height = 640 }
    }
    foreach ($table in $doc.Tables) {
        $table.AllowAutoFit = $true
        $table.AutoFitBehavior(2)          # wdAutoFitWindow
    }
    $doc.SaveAs2($Docx, 16)               # wdFormatDocumentDefault
    $doc.SaveAs2($Pdf, 17)                # wdFormatPDF
    $doc.Close($false)
    "saved"
} finally {
    $word.Quit()
    [System.Runtime.InteropServices.Marshal]::ReleaseComObject($word) | Out-Null
}
