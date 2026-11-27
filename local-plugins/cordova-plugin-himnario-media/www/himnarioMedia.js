var exec = require('cordova/exec');

var HimnarioMedia = {
    registerListener: function (onEvent, onError) {
        exec(onEvent, onError || function () {}, 'HimnarioMedia', 'registerListener', []);
    },
    playTrack: function (options, success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'playTrack', [options || {}]);
    },
    pause: function (success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'pause', []);
    },
    resume: function (success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'resume', []);
    },
    stop: function (success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'stop', []);
    },
    seekTo: function (positionSec, success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'seekTo', [{ positionSec: positionSec }]);
    },
    downloadFile: function (options, success, error) {
        exec(success || function () {}, error || function () {}, 'HimnarioMedia', 'downloadFile', [options || {}]);
    }
};

module.exports = HimnarioMedia;
