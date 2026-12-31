//
//  AbsDownloader.swift
//  App
//
//  Created by advplyr on 5/13/22.
//

import Foundation
import Capacitor
import RealmSwift

@objc(AbsDownloader)
public class AbsDownloader: CAPPlugin, CAPBridgedPlugin, URLSessionDownloadDelegate {
    public var identifier = "AbsDownloaderPlugin"
    public var jsName = "AbsDownloader"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "downloadLibraryItem", returnType: CAPPluginReturnPromise)
    ]
    
    static private let downloadsDirectory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    
    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: "AbsDownloader")
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 5
        return URLSession(configuration: config, delegate: self, delegateQueue: queue)
    }()
    private let progressStatusQueue = DispatchQueue(label: "progress-status-queue", attributes: .concurrent)
    private var downloadItemProgress = [String: DownloadItem]()
    private var monitoringProgressTimer: Timer?

    // Download queue management
    private let downloadQueueLock = NSLock()
    private var pendingDownloadTasks: [DownloadItemPartTask] = []
    private var activeDownloadTasks: Set<String> = [] // Track active task IDs
    private let maxConcurrentDownloads = 3
    
    
    // MARK: - Download Queue Management

    private func startNextDownloadInQueue() {
        downloadQueueLock.lock()
        defer { downloadQueueLock.unlock() }

        // Start downloads up to the max concurrent limit
        while activeDownloadTasks.count < maxConcurrentDownloads && !pendingDownloadTasks.isEmpty {
            let nextTask = pendingDownloadTasks.removeFirst()
            activeDownloadTasks.insert(nextTask.partId)
            AbsLogger.info(message: "Starting download for \(nextTask.filename) (\(activeDownloadTasks.count)/\(maxConcurrentDownloads) active, \(pendingDownloadTasks.count) pending)")
            nextTask.task.resume()
        }
    }

    private func markDownloadTaskCompleted(_ taskId: String) {
        downloadQueueLock.lock()
        activeDownloadTasks.remove(taskId)
        downloadQueueLock.unlock()

        // Try to start the next download
        startNextDownloadInQueue()
    }


    // MARK: - Progress handling

    public func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        handleDownloadTaskUpdate(downloadTask: downloadTask) { downloadItem, downloadItemPart in
            let realm = try Realm()
            let partId = downloadItemPart.id

            // Get fresh reference to the object in this realm
            guard let liveDownloadItemPart = realm.object(ofType: DownloadItemPart.self, forPrimaryKey: partId) else {
                throw LibraryItemDownloadError.downloadItemPartNotFound
            }

            // Don't replace an existing file with an error page
            guard isAcceptedDownloadResponse(downloadTask, serverAddress: downloadItem.serverAddress) else {
                try realm.write {
                    liveDownloadItemPart.completed = true
                    liveDownloadItemPart.failed = true
                }
                AbsLogger.error(message: "Download rejected for \(liveDownloadItemPart.filename ?? partId): unexpected response")
                throw LibraryItemDownloadError.failedDownload
            }

            try realm.write {
                liveDownloadItemPart.bytesDownloaded = liveDownloadItemPart.fileSize
                liveDownloadItemPart.progress = 100
                liveDownloadItemPart.completed = true
            }
            AbsLogger.info(message: "Download completed for \(liveDownloadItemPart.filename ?? partId)")
            
            do {
                // Move the downloaded file into place
                guard let destinationUrl = liveDownloadItemPart.destinationURL else {
                    throw LibraryItemDownloadError.downloadItemPartDestinationUrlNotDefined
                }
                try? FileManager.default.removeItem(at: destinationUrl)
                try FileManager.default.moveItem(at: location, to: destinationUrl)
                try realm.write {
                    liveDownloadItemPart.moved = true
                }
                AbsLogger.info(message: "Move completed for \(liveDownloadItemPart.filename ?? partId) to \(destinationUrl.path)")
            } catch {
                try realm.write {
                    liveDownloadItemPart.failed = true
                }
                throw error
            }
        }
    }
    
    public func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        handleDownloadTaskUpdate(downloadTask: task) { downloadItem, downloadItemPart in
            if let error = error {
                let realm = try Realm()
                let partId = downloadItemPart.id

                // Get fresh reference to the object in this realm
                guard let liveDownloadItemPart = realm.object(ofType: DownloadItemPart.self, forPrimaryKey: partId) else {
                    throw LibraryItemDownloadError.downloadItemPartNotFound
                }

                try realm.write {
                    liveDownloadItemPart.completed = true
                    liveDownloadItemPart.failed = true
                }
                throw error
            }
        }

        // Mark this task as completed and start the next download in queue
        if let taskId = task.taskDescription {
            markDownloadTaskCompleted(taskId)
        }
    }
    
    public func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        handleDownloadTaskUpdate(downloadTask: downloadTask) { downloadItem, downloadItemPart in
            // Calculate the download percentage
            let percentDownloaded = (Double(totalBytesWritten) / Double(totalBytesExpectedToWrite)) * 100

            // Only update the progress if we received accurate progress data
            if percentDownloaded >= 0.0 && percentDownloaded <= 100.0 {
                let realm = try Realm()
                let partId = downloadItemPart.id

                // Get fresh reference to the object in this realm
                guard let liveDownloadItemPart = realm.object(ofType: DownloadItemPart.self, forPrimaryKey: partId) else {
                    throw LibraryItemDownloadError.downloadItemPartNotFound
                }

                try realm.write {
                    liveDownloadItemPart.bytesDownloaded = Double(totalBytesWritten)
                    liveDownloadItemPart.progress = percentDownloaded
                }
            }
        }
    }
    
    // Called when downloads are complete on the background thread
    public func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        DispatchQueue.main.async {
            guard let appDelegate = UIApplication.shared.delegate as? AppDelegate,
                let backgroundCompletionHandler =
                appDelegate.backgroundCompletionHandler else {
                    return
            }
            backgroundCompletionHandler()
        }
    }
    
    private func handleDownloadTaskUpdate(downloadTask: URLSessionTask, progressHandler: DownloadProgressHandler) {
        do {
            guard let downloadItemPartId = downloadTask.taskDescription else { throw LibraryItemDownloadError.noTaskDescription }
            AbsLogger.info(message: "Received download update for \(downloadItemPartId)")
            
            // Find the download item
            let downloadItem = Database.shared.getDownloadItem(downloadItemPartId: downloadItemPartId)
            guard var downloadItem = downloadItem else { throw LibraryItemDownloadError.downloadItemNotFound }
        
            // Find the download item part
            let part = downloadItem.downloadItemParts.first(where: { $0.id == downloadItemPartId })
            guard let part = part else { throw LibraryItemDownloadError.downloadItemPartNotFound }
            
            // Call the progress handler
            do {
                try progressHandler(downloadItem, part)
                try? self.notifyListeners("onDownloadItemPartUpdate", data: part.asDictionary())
            } catch {
                AbsLogger.error(message: "Error while processing progress")
                debugPrint(error)
            }
            
            // Update the progress
            downloadItem = downloadItem.freeze()
            self.progressStatusQueue.async(flags: .barrier) {
                self.downloadItemProgress.updateValue(downloadItem, forKey: downloadItem.id!)
            }
            self.notifyDownloadProgress()
        } catch {
            AbsLogger.error(message: "DownloadItemError")
            debugPrint(error)
        }
    }
    
    // We want to handle updating the UI in the background and throttled so we don't overload the UI with progress updates
    private func notifyDownloadProgress() {
        if self.monitoringProgressTimer?.isValid ?? false {
            AbsLogger.info(message: "Already monitoring progress, no need to start timer again")
        } else {
            DispatchQueue.runOnMainQueue {
                self.monitoringProgressTimer = Timer.scheduledTimer(withTimeInterval: 0.2, repeats: true, block: { [unowned self] t in
                    AbsLogger.info(message: "Starting monitoring download progress...")
                    
                    // Fetch active downloads in a thread-safe way
                    func fetchActiveDownloads() -> [String: DownloadItem]? {
                        self.progressStatusQueue.sync {
                            let activeDownloads = self.downloadItemProgress
                            if activeDownloads.isEmpty {
                                AbsLogger.info(message: "Finishing monitoring download progress...")
                                t.invalidate()
                            }
                            return activeDownloads
                        }
                    }
                    
                    // Remove a completed download item in a thread-safe way
                    func handleDoneDownloadItem(_ item: DownloadItem) {
                        self.progressStatusQueue.async(flags: .barrier) {
                            self.downloadItemProgress.removeValue(forKey: item.id!)
                        }
                        self.handleDownloadTaskCompleteFromDownloadItem(item)
                        if let item = Database.shared.getDownloadItem(downloadItemId: item.id!) {
                            try? item.delete()
                        }
                    }
                    
                    // Check for items done downloading
                    if let activeDownloads = fetchActiveDownloads() {
                        for item in activeDownloads.values {
                            if item.isDoneDownloading() { handleDoneDownloadItem(item) }
                        }
                    }
                })
            }
        }
    }
    
    private func handleDownloadTaskCompleteFromDownloadItem(_ downloadItem: DownloadItem) {
        var statusNotification = [String: Any]()
        statusNotification["libraryItemId"] = downloadItem.id
        
        if ( downloadItem.didDownloadSuccessfully() ) {
            ApiClient.getLibraryItemWithProgress(libraryItemId: downloadItem.libraryItemId!, episodeId: downloadItem.episodeId) { [weak self] libraryItem in
                guard let libraryItem = libraryItem else { AbsLogger.error(message: "LibraryItem not found"); return }
                let localDirectory = libraryItem.id
                var coverFile: String?
                
                // Assemble the local library item
                let files = downloadItem.downloadItemParts.filter({ $0.failed == false }).enumerated().compactMap { _, part -> LocalFile? in
                    var mimeType = part.mimeType()
                    if part.filename == "cover.jpg" {
                        coverFile = part.destinationUri
                        mimeType = "image/jpg"
                    }
                    return LocalFile(libraryItem.id, part.filename!, mimeType!, part.destinationUri!, fileSize: Int(part.destinationURL!.fileSize))
                }
                var localLibraryItem = Database.shared.getLocalLibraryItem(byServerLibraryItemId: libraryItem.id)
                if (localLibraryItem != nil && localLibraryItem!.isPodcast) {
                    try? Realm().write {
                        try? localLibraryItem?.addFiles(files, item: libraryItem)
                    }
                } else {
                    localLibraryItem = LocalLibraryItem(libraryItem, localUrl: localDirectory, server: Store.serverConfig!, files: files, coverPath: coverFile)
                    try? Database.shared.saveLocalLibraryItem(localLibraryItem: localLibraryItem!)
                }
                
                statusNotification["localLibraryItem"] = try? localLibraryItem.asDictionary()
                
                if let progress = libraryItem.userMediaProgress {
                    let episode = downloadItem.media?.episodes.first(where: { $0.id == downloadItem.episodeId })
                    let localMediaProgress = LocalMediaProgress(localLibraryItem: localLibraryItem!, episode: episode, progress: progress)
                    try? localMediaProgress.save()
                    statusNotification["localMediaProgress"] = try? localMediaProgress.asDictionary()
                }
                
                self?.notifyListeners("onItemDownloadComplete", data: statusNotification)
            }
        } else {
            self.notifyListeners("onItemDownloadComplete", data: statusNotification)
        }
    }
    
    
    // MARK: - Capacitor functions
    
    @objc func downloadLibraryItem(_ call: CAPPluginCall) {
        let libraryItemId = call.getString("libraryItemId")
        var episodeId = call.getString("episodeId")
        if ( episodeId == "null" ) { episodeId = nil }
        
        AbsLogger.info(message: "Download library item \(libraryItemId ?? "N/A") / episode \(episodeId ?? "N/A")")
        guard let libraryItemId = libraryItemId else { return call.resolve(["error": "libraryItemId not specified"]) }
        
        ApiClient.getLibraryItemWithProgress(libraryItemId: libraryItemId, episodeId: episodeId) { [weak self] libraryItem in
            if let libraryItem = libraryItem {
                AbsLogger.info(message: "Got library item from server \(libraryItem.id)")
                do {
                    if let episodeId = episodeId {
                        // Download a podcast episode
                        guard libraryItem.mediaType == "podcast" else { throw LibraryItemDownloadError.libraryItemNotPodcast }
                        let episode = libraryItem.media?.episodes.enumerated().first(where: { $1.id == episodeId })?.element
                        guard let episode = episode else { throw LibraryItemDownloadError.podcastEpisodeNotFound }
                        try self?.startLibraryItemDownload(libraryItem, episode: episode)
                    } else {
                        // Download a book
                        try self?.startLibraryItemDownload(libraryItem)
                    }
                    call.resolve()
                } catch {
                    debugPrint(error)
                    call.resolve(["error": "Failed to download"])
                }
            } else {
                call.resolve(["error": "Server request failed"])
            }
        }
    }
    
    private func startLibraryItemDownload(_ item: LibraryItem) throws {
        try startLibraryItemDownload(item, episode: nil)
    }
    
    private func startLibraryItemDownload(_ item: LibraryItem, episode: PodcastEpisode?) throws {
        let tracks = List<AudioTrack>()
        var episodeId: String?
        
        // Handle the different media type downloads
        switch item.mediaType {
        case "book":
            guard item.media?.tracks.count ?? 0 > 0 || item.media?.ebookFile != nil else { throw LibraryItemDownloadError.noTracks }
            item.media?.tracks.forEach { t in tracks.append(AudioTrack.detachCopy(of: t)!) }
        case "podcast":
            guard let episode = episode else { throw LibraryItemDownloadError.podcastEpisodeNotFound }
            guard let podcastTrack = episode.audioTrack else { throw LibraryItemDownloadError.noTracks }
            episodeId = episode.id
            tracks.append(AudioTrack.detachCopy(of: podcastTrack)!)
        default:
            throw LibraryItemDownloadError.unknownMediaType
        }
        
        // Queue up everything for downloading
        let downloadItem = DownloadItem(libraryItem: item, episodeId: episodeId, server: Store.serverConfig!)
        var tasks = [DownloadItemPartTask]()
        for (i, track) in tracks.enumerated() {
            let task = try startLibraryItemTrackDownload(downloadItemId: downloadItem.id!, item: item, position: i, track: track, episode: episode)
            downloadItem.downloadItemParts.append(task.part)
            tasks.append(task)
        }
        
        if (item.media?.ebookFile != nil) {
            let task = try startLibraryItemEbookDownload(downloadItemId: downloadItem.id!, item: item, ebookFile: item.media!.ebookFile!)
            downloadItem.downloadItemParts.append(task.part)
            tasks.append(task)
        }
        
        // Also download the cover
        if item.media?.coverPath != nil && !(item.media?.coverPath!.isEmpty ?? true) {
            if let task = try? startLibraryItemCoverDownload(downloadItemId: downloadItem.id!, item: item) {
                downloadItem.downloadItemParts.append(task.part)
                tasks.append(task)
            }
        }
        
        // Notify client of download item
        try? self.notifyListeners("onDownloadItem", data: downloadItem.asDictionary())
        
        // Persist in the database before status start coming in
        try Database.shared.saveDownloadItem(downloadItem)

        // Add all tasks to the download queue
        AbsLogger.info(message: "Added \(tasks.count) tasks to download queue. Starting downloads...")
        queueDownloadTasks(tasks, serverAddress: downloadItem.serverAddress)
    }
    
    private func startLibraryItemTrackDownload(downloadItemId: String, item: LibraryItem, position: Int, track: AudioTrack, episode: PodcastEpisode?) throws -> DownloadItemPartTask {
        AbsLogger.info(message: "TRACK \(track.contentUrl!)")

        // If we don't name metadata, then we can't proceed
        guard let filename = track.metadata?.filename else {
            throw LibraryItemDownloadError.noMetadata
        }

        let serverUrl = urlForTrack(item: item, track: track)
        let itemDirectory = try createLibraryItemFileDirectory(item: item)
        let localUrl = "\(itemDirectory)/\(filename)"

        let task = serverDownloadTask(url: serverUrl)
        let part = DownloadItemPart(downloadItemId: downloadItemId, filename: filename, destination: localUrl, itemTitle: track.title ?? "Unknown", serverPath: Store.serverConfig!.address, audioTrack: track, episode: episode, ebookFile: nil, size: track.metadata?.size ?? 0)

        // Store the id on the task so the download item can be pulled from the database later
        task.taskDescription = part.id

        return DownloadItemPartTask(part: part, task: task, partId: part.id, filename: filename)
    }
    
    private func startLibraryItemEbookDownload(downloadItemId: String, item: LibraryItem, ebookFile: EBookFile) throws -> DownloadItemPartTask {
        let filename = ebookFile.metadata?.filename ?? "ebook.\(ebookFile.ebookFormat)"
        let serverPath = "/api/items/\(item.id)/file/\(ebookFile.ino)/download"
        let itemDirectory = try createLibraryItemFileDirectory(item: item)
        let localUrl = "\(itemDirectory)/\(filename)"

        let part = DownloadItemPart(downloadItemId: downloadItemId, filename: filename, destination: localUrl, itemTitle: filename, serverPath: serverPath, audioTrack: nil, episode: nil, ebookFile: ebookFile, size: ebookFile.metadata?.size ?? 0)
        let task = serverDownloadTask(url: part.downloadURL!)

        // Store the id on the task so the download item can be pulled from the database later
        task.taskDescription = part.id

        return DownloadItemPartTask(part: part, task: task, partId: part.id, filename: filename)
    }
    
    private func startLibraryItemCoverDownload(downloadItemId: String, item: LibraryItem) throws -> DownloadItemPartTask {
        let filename = "cover.jpg"
        let serverPath = "/api/items/\(item.id)/cover"
        let itemDirectory = try createLibraryItemFileDirectory(item: item)
        let localUrl = "\(itemDirectory)/\(filename)"

        // Find library file to get cover size
        let coverLibraryFile = item.libraryFiles.first(where: {
            $0.metadata?.path == item.media?.coverPath
        })

        let part = DownloadItemPart(downloadItemId: downloadItemId, filename: filename, destination: localUrl, itemTitle: "cover", serverPath: serverPath, audioTrack: nil, episode: nil, ebookFile: nil, size: coverLibraryFile?.metadata?.size ?? 0)
        let task = serverDownloadTask(url: part.downloadURL!)

        // Store the id on the task so the download item can be pulled from the database later
        task.taskDescription = part.id

        return DownloadItemPartTask(part: part, task: task, partId: part.id, filename: filename)
    }
    
    private func serverDownloadTask(url: URL) -> URLSessionDownloadTask {
        var request = URLRequest(url: url)
        CustomHeaders.apply(to: &request)
        return session.downloadTask(with: request)
    }

    // Background sessions follow redirects without a callback, so parts with custom headers
    // are first probed in a foreground session
    private func queueDownloadTasks(_ tasks: [DownloadItemPartTask], serverAddress: String?) {
        var probed: [(partTask: DownloadItemPartTask, url: URL)] = []
        for partTask in tasks {
            guard let url = partTask.task.originalRequest?.url, !CustomHeaders.forUrl(url).isEmpty else {
                enqueueDownloadTask(partTask)
                continue
            }
            probed.append((partTask: partTask, url: url))
        }
        guard !probed.isEmpty else { return }

        let delegate = RedirectProbeDelegate(serverAddress: serverAddress)
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        let probeSession = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        for item in probed {
            var probeRequest = URLRequest(url: item.url)
            probeRequest.setValue("bytes=0-0", forHTTPHeaderField: "Range")
            CustomHeaders.apply(to: &probeRequest)

            let probeTask = probeSession.dataTask(with: probeRequest)
            let partTask = item.partTask
            delegate.register(probeTask) { [weak self] success in
                if success {
                    self?.enqueueDownloadTask(partTask)
                } else {
                    AbsLogger.error(message: "Download probe failed for \(partTask.filename)")
                    self?.failDownloadTask(partTask.task)
                }
            }
            probeTask.resume()
        }
        probeSession.finishTasksAndInvalidate()
    }

    private func enqueueDownloadTask(_ partTask: DownloadItemPartTask) {
        downloadQueueLock.lock()
        pendingDownloadTasks.append(partTask)
        downloadQueueLock.unlock()

        // Start downloading (up to maxConcurrentDownloads at a time)
        startNextDownloadInQueue()
    }

    private func failDownloadTask(_ downloadTask: URLSessionDownloadTask) {
        handleDownloadTaskUpdate(downloadTask: downloadTask) { _, downloadItemPart in
            let realm = try Realm()
            guard let liveDownloadItemPart = realm.object(ofType: DownloadItemPart.self, forPrimaryKey: downloadItemPart.id) else {
                throw LibraryItemDownloadError.downloadItemPartNotFound
            }
            try realm.write {
                liveDownloadItemPart.completed = true
                liveDownloadItemPart.failed = true
            }
            throw LibraryItemDownloadError.failedDownload
        }
        // Never queued, cancel to release it from the session
        downloadTask.cancel()
    }

    // With custom headers, the file must also come from the server
    private func isAcceptedDownloadResponse(_ downloadTask: URLSessionDownloadTask, serverAddress: String?) -> Bool {
        guard let response = downloadTask.response as? HTTPURLResponse, (200..<300).contains(response.statusCode) else {
            return false
        }
        guard let requestUrl = downloadTask.originalRequest?.url, !CustomHeaders.forUrl(requestUrl).isEmpty else {
            return true
        }
        guard let finalUrl = response.url, let serverAddress = serverAddress else { return false }
        return CustomHeaders.isUrl(finalUrl, onServer: serverAddress)
    }

    private func urlForTrack(item: LibraryItem, track: AudioTrack) -> URL {
        // TODO: Future server release should include ino with AudioFile or FileMetadata
        let trackPath = track.metadata?.path ?? ""
        
        var audioFileIno = ""
        if (item.mediaType == "podcast") {
            let podcastEpisodes = item.media?.episodes ?? List<PodcastEpisode>()
            let matchingEpisode = podcastEpisodes.first(where: { $0.audioFile?.metadata?.path == trackPath })
            audioFileIno = matchingEpisode?.audioFile?.ino ?? ""
        } else {
            let audioFiles = item.media?.audioFiles ?? List<AudioFile>()
            let matchingAudioFile = audioFiles.first(where: { $0.metadata?.path == trackPath })
            audioFileIno = matchingAudioFile?.ino ?? ""
        }

        let urlstr = "\(Store.serverConfig!.address)/api/items/\(item.id)/file/\(audioFileIno)/download?token=\(Store.serverConfig!.token)"
        return URL(string: urlstr)!
    }
    
    private func createLibraryItemFileDirectory(item: LibraryItem) throws -> String {
        let itemDirectory = item.id
        AbsLogger.info(message: "ITEM DIR \(itemDirectory)")
        
        guard AbsDownloader.itemDownloadFolder(path: itemDirectory) != nil else {
            AbsLogger.error(message: "Failed to CREATE LI DIRECTORY \(itemDirectory)")
            throw LibraryItemDownloadError.failedDirectory
        }
        
        return itemDirectory
    }
    
    static func itemDownloadFolder(path: String) -> URL? {
        do {
            var itemFolder = AbsDownloader.downloadsDirectory.appendingPathComponent(path)
            
            if !FileManager.default.fileExists(atPath: itemFolder.path) {
                try FileManager.default.createDirectory(at: itemFolder, withIntermediateDirectories: true)
            }
            
            // Make sure we don't backup download files to iCloud
            var resourceValues = URLResourceValues()
            resourceValues.isExcludedFromBackup = true
            try itemFolder.setResourceValues(resourceValues)
            
            return itemFolder
        } catch {
            AbsLogger.error(message: "Failed to CREATE LI DIRECTORY \(error)", error: error)
            return nil
        }
    }
    
}


// MARK: - Class structs

typealias DownloadProgressHandler = (_ downloadItem: DownloadItem, _ downloadItemPart: DownloadItemPart) throws -> Void

struct DownloadItemPartTask {
    let part: DownloadItemPart
    let task: URLSessionDownloadTask
    let partId: String // Cache the ID to avoid cross-thread Realm access
    let filename: String // Cache the filename to avoid cross-thread Realm access
}

enum LibraryItemDownloadError: String, Error {
    case noTracks = "No tracks on library item"
    case noMetadata = "No metadata for track, unable to download"
    case libraryItemNotPodcast = "Library item is not a podcast but episode was requested"
    case podcastEpisodeNotFound = "Invalid podcast episode not found"
    case podcastOnlySupported = "Only podcasts are supported for this function"
    case unknownMediaType = "Unknown media type"
    case failedDirectory = "Failed to create directory"
    case failedDownload = "Failed to download item"
    case noTaskDescription = "No task description"
    case downloadItemNotFound = "DownloadItem not found"
    case downloadItemPartNotFound = "DownloadItemPart not found"
    case downloadItemPartDestinationUrlNotDefined = "DownloadItemPart destination URL not defined"
    case libraryItemNotFound = "LibraryItem not found for id"
}
