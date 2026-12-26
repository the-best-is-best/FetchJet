#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

typedef NS_ENUM(NSInteger, FJTorrentState) {
    FJTorrentStateConnecting,
    FJTorrentStateCheckingFiles,
    FJTorrentStateCheckingResumeData,
    FJTorrentStateDownloadingMetadata,
    FJTorrentStateDownloading,
    FJTorrentStateFinished,
    FJTorrentStateSeeding,
};

typedef NS_ENUM(uint8_t, FJFilePriority) {
    FJFilePriorityDontDownload = 0,
    FJFilePriorityLow = 1,
    FJFilePriorityDefault = 4,
    FJFilePriorityTop = 7,
};

@interface FJTorrentFile : NSObject
@property(nonatomic, readonly) NSInteger index;
@property(nonatomic, readonly, copy) NSString *path;
@property(nonatomic, readonly) int64_t size;
@end

@interface FJTorrentInfo : NSObject
@property(nonatomic, readonly, copy) NSString *name;
@property(nonatomic, readonly, copy) NSString *infoHash;
@property(nonatomic, readonly) NSInteger fileCount;
@property(nonatomic, readonly, copy) NSArray<FJTorrentFile *> *files;
@property(nonatomic, readonly) int64_t totalSize;
@property(nonatomic, readonly, copy) NSData *torrentData;
@end

@interface FJTorrentStatus : NSObject
@property(nonatomic, readonly) FJTorrentState state;
@property(nonatomic, readonly) BOOL isPaused;
@property(nonatomic, readonly) BOOL isFinished;
@property(nonatomic, readonly) BOOL isSeeding;
@property(nonatomic, readonly) BOOL hasMetadata;
@property(nonatomic, readonly, copy, nullable) NSString *errorMessage;
@property(nonatomic, readonly) int64_t totalWanted;
@property(nonatomic, readonly) int64_t totalWantedDone;
@property(nonatomic, readonly) int64_t downloadRate;
@property(nonatomic, readonly) int64_t uploadRate;
@property(nonatomic, readonly) int32_t peers;
@property(nonatomic, readonly) int32_t seeds;
@property(nonatomic, readonly, copy) NSArray<NSNumber *> *fileProgress;
@property(nonatomic, readonly) int64_t totalUploaded;
@property(nonatomic, readonly) int64_t totalDownloaded;
@end

@interface FJTorrentTracker : NSObject
@property(nonatomic, readonly, copy) NSString *url;
@property(nonatomic, readonly, copy) NSString *state;
@property(nonatomic, readonly, copy) NSString *message;
@end

@interface FJTorrentPeer : NSObject
@property(nonatomic, readonly, copy) NSString *address;
@property(nonatomic, readonly, copy) NSString *client;
@property(nonatomic, readonly) int64_t downloadRate;
@property(nonatomic, readonly) int64_t uploadRate;
@property(nonatomic, readonly) float progress;
@property(nonatomic, readonly) BOOL isSeed;
@end

@interface FJTorrentPieces : NSObject
@property(nonatomic, readonly) int32_t count;
@property(nonatomic, readonly) int32_t have;
@property(nonatomic, readonly) int64_t pieceLength;
@end

NS_SWIFT_NAME(TorrentSession)
@interface FJTorrentSession : NSObject

@property(class, nonatomic, readonly) NSString *libtorrentVersion;

- (instancetype)init NS_UNAVAILABLE;

- (nullable instancetype)initWithListenPort:(NSInteger)port
                                  userAgent:(NSString *)userAgent
                            peerFingerprint:(NSString *)fingerprint
                                  proxyKind:(NSInteger)kind
                                       host:(NSString *)host
                                  proxyPort:(NSInteger)proxyPort
                                       user:(NSString *)user
                                   password:(NSString *)password
                                portMapping:(BOOL)portMapping
                                        dht:(BOOL)dht
                             localDiscovery:(BOOL)localDiscovery
                                      error:(NSError **)error NS_DESIGNATED_INITIALIZER;

+ (nullable FJTorrentInfo *)infoFromTorrentData:(NSData *)data error:(NSError **)error NS_SWIFT_NAME(info(torrentData:));

- (nullable NSString *)findMagnet:(NSString *)uri NS_SWIFT_NAME(find(magnet:));

- (nullable NSString *)findTorrentData:(NSData *)data NS_SWIFT_NAME(find(torrentData:));

- (nullable NSString *)addMagnet:(NSString *)uri savePath:(NSString *)savePath error:(NSError **)error NS_SWIFT_NAME(add(magnet:savePath:));

- (nullable NSString *)addTorrentData:(NSData *)data
                             savePath:(NSString *)savePath
                       filePriorities:(NSArray<NSNumber *> *)priorities
                                error:(NSError **)error NS_SWIFT_NAME(add(torrentData:savePath:filePriorities:));

- (nullable FJTorrentStatus *)statusFor:(NSString *)key NS_SWIFT_NAME(status(_:));

- (nullable FJTorrentInfo *)infoFor:(NSString *)key NS_SWIFT_NAME(info(_:));

- (void)pause:(NSString *)key;

- (void)resume:(NSString *)key;

- (void)remove:(NSString *)key deleteFiles:(BOOL)deleteFiles NS_SWIFT_NAME(remove(_:deleteFiles:));

- (void)setFilePriorities:(NSArray<NSNumber *> *)priorities for:(NSString *)key NS_SWIFT_NAME(setFilePriorities(_:for:));

- (void)setDownloadLimit:(int64_t)download uploadLimit:(int64_t)upload for:(NSString *)key NS_SWIFT_NAME(setLimits(download:upload:for:));

- (NSArray<FJTorrentTracker *> *)trackersFor:(NSString *)key NS_SWIFT_NAME(trackers(_:));

- (NSArray<FJTorrentPeer *> *)peersFor:(NSString *)key NS_SWIFT_NAME(peers(_:));

- (BOOL)addTracker:(NSString *)url for:(NSString *)key NS_SWIFT_NAME(addTracker(_:for:));

- (BOOL)forceRecheck:(NSString *)key NS_SWIFT_NAME(forceRecheck(_:));

- (nullable NSString *)magnetLinkFor:(NSString *)key NS_SWIFT_NAME(magnetLink(_:));

- (BOOL)setFirstLastPiecesFirst:(BOOL)on for:(NSString *)key NS_SWIFT_NAME(setFirstLastPiecesFirst(_:for:));

- (nullable FJTorrentPieces *)piecesFor:(NSString *)key NS_SWIFT_NAME(pieces(_:));

- (int64_t)uploadedBytesFor:(NSString *)key NS_SWIFT_NAME(uploadedBytes(_:));

- (BOOL)setNetworkConfigurationKind:(NSInteger)kind
                                  host:(NSString *)host port:(NSInteger)port
                                  user:(NSString *)user password:(NSString *)password
                           portMapping:(BOOL)portMapping dht:(BOOL)dht localDiscovery:(BOOL)localDiscovery
    NS_SWIFT_NAME(setNetworkConfiguration(kind:host:port:user:password:portMapping:dht:localDiscovery:));

- (void)shutdown;

@end

NS_ASSUME_NONNULL_END
